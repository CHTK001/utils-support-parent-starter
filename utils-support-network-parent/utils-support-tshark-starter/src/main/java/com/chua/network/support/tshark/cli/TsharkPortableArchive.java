package com.chua.network.support.tshark.cli;

import com.chua.common.support.lang.cmd.CmdExecutors;
import com.chua.common.support.lang.cmd.CmdResult;
import com.chua.common.support.network.download.extractor.Extractor;
import com.chua.common.support.network.download.extractor.ExtractorFactory;
import com.chua.common.support.utils.PathContainment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * tshark 便携包解压与安装目录整理。
 *
 * <p>只处理「已经下载到本地」的便携包：识别 ZIP / TAR / TAR.GZ / TAR.XZ / DEB，
 * 校验成员不含绝对路径与链接（防目录穿越），解压到暂存目录后把内容复制进安装目录。</p>
 *
 * <p>所有外部命令（{@code tar} / {@code ar}）都经 {@link CmdExecutors} 执行并受
 * {@link TsharkCliConfig#installTimeoutSeconds()} 约束。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
final class TsharkPortableArchive {

    /**
     * 可执行文件在解压目录中的最大搜索深度
     */
    private static final int MAX_EXECUTABLE_DEPTH = 4;

    private static final byte[] ZIP_MAGIC = {(byte) 'P', (byte) 'K'};
    private static final byte[] GZIP_MAGIC = {0x1F, (byte) 0x8B};
    private static final byte[] XZ_MAGIC = {(byte) 0xFD, '7', 'z', 'X', 'Z', 0};
    private static final byte[] AR_MAGIC = "!<arch>\n".getBytes(StandardCharsets.US_ASCII);

    /**
     * DEB 包里的数据归档成员名
     */
    private static final String DEB_DATA_MEMBER = "data\\.tar(?:\\.(?:gz|xz))?";

    private TsharkPortableArchive() {
    }

    /**
     * 解压便携包到目标目录
     *
     * @param archive     便携包
     * @param destination 解压目标目录
     * @param config      安装配置（提供超时）
     * @throws TsharkArtifactInstaller.InstallException 无法识别格式或成员不安全
     * @throws IOException                              读写失败
     */
    static void extract(Path archive, Path destination, TsharkCliConfig config)
            throws TsharkArtifactInstaller.InstallException, IOException {
        byte[] header;
        try (InputStream input = Files.newInputStream(archive)) {
            header = input.readNBytes(512);
        }
        if (startsWith(header, AR_MAGIC)) {
            extractDeb(archive, destination, config);
            return;
        }
        boolean zip = startsWith(header, ZIP_MAGIC);
        boolean tar = startsWith(header, GZIP_MAGIC)
                || startsWith(header, XZ_MAGIC)
                || (header.length >= 262
                && "ustar".equals(new String(header, 257, 5, StandardCharsets.US_ASCII)));
        if (!zip && !tar) {
            throw new TsharkArtifactInstaller.InstallException(
                    "无法识别的便携包格式，仅支持 ZIP、TAR、TAR.GZ、TAR.XZ 与 DEB", null);
        }
        validateArchive(archive, destination, config);
        if (zip) {
            Extractor extractor = ExtractorFactory.getExtractor("tshark-portable.zip");
            if (extractor == null || !extractor.extract(archive.toFile(), destination.toFile())) {
                throw new TsharkArtifactInstaller.InstallException("ZIP 便携包解压失败", null);
            }
            return;
        }
        runTool(new String[]{"tar", "-xf", archive.toString(), "-C", destination.toString()},
                null, config, "解压 TAR 便携包");
    }

    /**
     * 在解压目录里查找 tshark 可执行文件
     *
     * @param root 解压目录
     * @return 可执行文件，未找到返回空
     */
    static Optional<Path> findExecutable(Path root) {
        if (!Files.isDirectory(root)) {
            return Optional.empty();
        }
        String executableName = TsharkArtifactResolver.executableName().toLowerCase(Locale.ROOT);
        try (Stream<Path> paths = Files.walk(root, MAX_EXECUTABLE_DEPTH)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> executableName.equals(
                            path.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .min(Comparator.comparingInt(Path::getNameCount));
        } catch (IOException exception) {
            return Optional.empty();
        }
    }

    /**
     * 把解压目录内容复制进安装目录
     *
     * @param source      解压目录
     * @param destination 安装目录
     * @throws IOException 读写失败或包含链接/特殊文件
     */
    static void copyToInstall(Path source, Path destination) throws IOException {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                if (Files.isSymbolicLink(path)) {
                    throw new IOException("便携包包含符号链接: " + source.relativize(path));
                }
                Path target = PathContainment.requireWithin(destination,
                        destination.resolve(source.relativize(path)));
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(target);
                    continue;
                }
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES);
                    continue;
                }
                throw new IOException("便携包包含非普通文件: " + source.relativize(path));
            }
        }
    }

    /**
     * 解压 DEB：先取出 data.tar* 成员，再按 tar 处理
     *
     * @param archive     DEB 包
     * @param destination 解压目标目录
     * @param config      安装配置
     * @throws TsharkArtifactInstaller.InstallException 无数据归档成员
     * @throws IOException                              读写失败
     */
    private static void extractDeb(Path archive, Path destination, TsharkCliConfig config)
            throws TsharkArtifactInstaller.InstallException, IOException {
        String members = runTool(new String[]{"ar", "t", archive.toString()},
                null, config, "列出 DEB 成员");
        String dataMember = members.lines()
                .map(String::trim)
                .filter(name -> name.matches(DEB_DATA_MEMBER))
                .findFirst()
                .orElseThrow(() -> new TsharkArtifactInstaller.InstallException(
                        "DEB 便携包中没有 data.tar、data.tar.gz 或 data.tar.xz", null));
        Path temporary = Files.createTempDirectory(destination.getParent(), ".portable-deb-");
        Path innerArchive = temporary.resolve(dataMember);
        try {
            runTool(new String[]{"ar", "x", archive.toString(), dataMember},
                    temporary, config, "读取 DEB 数据归档");
            extract(innerArchive, destination, config);
        } finally {
            Files.deleteIfExists(innerArchive);
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 校验便携包成员：拒绝绝对路径、越界路径与链接
     *
     * @param archive     便携包
     * @param destination 解压目标目录
     * @param config      安装配置
     * @throws TsharkArtifactInstaller.InstallException 成员不安全
     */
    private static void validateArchive(Path archive, Path destination, TsharkCliConfig config)
            throws TsharkArtifactInstaller.InstallException {
        String names = runTool(new String[]{"tar", "-tf", archive.toString()},
                null, config, "检查便携包成员");
        for (String name : names.split("\\R")) {
            if (name.isBlank()) {
                continue;
            }
            String portableName = name.replace('\\', '/');
            if (portableName.startsWith("/") || portableName.matches("^[A-Za-z]:.*")) {
                throw new TsharkArtifactInstaller.InstallException(
                        "便携包包含绝对路径成员: " + name, null);
            }
            try {
                PathContainment.requireWithin(destination, destination.resolve(portableName));
            } catch (SecurityException exception) {
                throw new TsharkArtifactInstaller.InstallException(
                        "便携包成员越出解包目录: " + name, exception);
            }
        }
        String details = runTool(new String[]{"tar", "-tvf", archive.toString()},
                null, config, "检查便携包链接");
        for (String line : details.split("\\R")) {
            if (line.isEmpty()) {
                continue;
            }
            char type = line.charAt(0);
            if (type == 'l' || type == 'h'
                    || line.contains(" link to ") || line.contains(" -> ")) {
                throw new TsharkArtifactInstaller.InstallException(
                        "便携包包含链接成员，拒绝解压: " + line, null);
            }
        }
    }

    /**
     * 执行外部命令，失败时转成带动作名的安装异常
     *
     * @param command   命令行
     * @param directory 工作目录，可为空
     * @param config    安装配置
     * @param action    动作名
     * @return 标准输出
     * @throws TsharkArtifactInstaller.InstallException 命令失败或超时
     */
    private static String runTool(String[] command, Path directory,
                                  TsharkCliConfig config, String action)
            throws TsharkArtifactInstaller.InstallException {
        CmdResult result = CmdExecutors.execute(command, config.installTimeoutSeconds(),
                TimeUnit.SECONDS, directory == null ? null : directory.toFile(),
                Map.of(), null);
        if (!result.isSuccess()) {
            String detail = result.isTimeout()
                    ? "执行超时" : "退出码 " + result.getExitCode();
            throw new TsharkArtifactInstaller.InstallException(
                    action + "失败，" + detail + ": " + result.getStderr(),
                    result.getThrowable());
        }
        return result.getStdout();
    }

    /**
     * 判断字节头是否以指定魔术字开始
     *
     * @param header 字节头
     * @param magic  魔术字
     * @return 命中返回 true
     */
    private static boolean startsWith(byte[] header, byte[] magic) {
        if (header.length < magic.length) {
            return false;
        }
        for (int index = 0; index < magic.length; index++) {
            if (header[index] != magic[index]) {
                return false;
            }
        }
        return true;
    }
}
