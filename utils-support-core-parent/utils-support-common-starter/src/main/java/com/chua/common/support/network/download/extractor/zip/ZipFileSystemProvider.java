package com.chua.common.support.network.download.extractor.zip;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.spi.FileSystemProvider;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * NIO ZIP 文件系统提供者（scheme = {@code zip}）。
 *
 * <p>由 {@code META-INF/services/java.nio.file.spi.FileSystemProvider} 注册，任何把本模块
 * 打进 classpath 的宿主都能用 {@link java.nio.file.FileSystems#newFileSystem(URI, Map)} 打开
 * 一个 ZIP 归档，然后以普通 {@code Path}/{@code Files} API 读取条目、目录、属性并写入新条目。
 * 读侧复用 {@link ZipReader}（store/deflate、ZipCrypto、WinZip AES、Zip64、分卷、
 * CRC 校验），写侧在 {@code close()} 时用 {@link ZipWriter} 把工作区重建归档——纯 JDK，零三方压缩库。</p>
 *
 * <p>URI 形态（与 JDK {@code jar:} 同款，只是 scheme 换成 {@code zip}）：</p>
 * <pre>
 * zip:file:///C:/data/archive.zip        → 打开整个归档
 * zip:file:///C:/data/archive.zip!/a/b   → 归档内路径（getPath / Path.of）
 * </pre>
 *
 * <p>环境参数（{@code env}）：{@code charset}、{@code password}（加密条目读取/写入）、
 * {@code compressionLevel}（-1..9，默认 -1 = deflate 默认等级）、{@code encryption}
 * （{@code none|zip-crypto|aes128|aes192|aes256}，默认 none）、{@code zip64}、{@code splitSize}、
 * {@code readonly}、{@code create}（归档不存在时是否允许创建）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ZipFileSystemProvider extends FileSystemProvider {

    private static final String SCHEME = "zip";

    /**
     * 已打开的归档（绝对路径）→ 文件系统。一个归档进程内只能开一个文件系统（与 JDK jar 同口径）。
     */
    private static final Map<Path, ChuaZipFileSystem> FILESYSTEMS = new HashMap<>();

    @Override
    public String getScheme() {
        return SCHEME;
    }

    @Override
    public FileSystem newFileSystem(URI uri, Map<String, ?> env) throws IOException {
        Map<String, ?> options = env == null ? Collections.emptyMap() : env;
        if (options.get("path") != null) {
            // 允许用 env 的 path 键直接指定归档 Path，绕开 URI 解析（与 jdk.zipfs 的 path 键同口径）
            Object value = options.get("path");
            Path archive = value instanceof Path ? (Path) value : Path.of(value.toString());
            return newFileSystem(archive, env);
        }
        return newFileSystem(parseArchive(uri), env);
    }

    @Override
    public FileSystem newFileSystem(Path path, Map<String, ?> env) throws IOException {
        Objects.requireNonNull(path, "path");
        Path archive = path.toAbsolutePath().normalize();
        synchronized (FILESYSTEMS) {
            if (FILESYSTEMS.containsKey(archive)) {
                throw new FileSystemAlreadyExistsException(archive.toString());
            }
            ChuaZipFileSystem fs = new ChuaZipFileSystem(this, archive, env);
            FILESYSTEMS.put(archive, fs);
            return fs;
        }
    }

    @Override
    public FileSystem getFileSystem(URI uri) {
        Path archive = parseArchive(uri).toAbsolutePath().normalize();
        synchronized (FILESYSTEMS) {
            ChuaZipFileSystem fs = FILESYSTEMS.get(archive);
            if (fs == null) {
                throw new FileSystemNotFoundException(uri.toString());
            }
            return fs;
        }
    }

    @Override
    public Path getPath(URI uri) {
        if (!SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("不是 " + SCHEME + " scheme：" + uri);
        }
        String ssp = uri.getSchemeSpecificPart();
        int bang = ssp.indexOf('!');
        if (bang < 0) {
            throw new IllegalArgumentException("归档内路径 URI 必须带 '!'（如 zip:file:///x.zip!/a/b）：" + uri);
        }
        String archivePart = ssp.substring(0, bang);
        String inner = ssp.substring(bang + 1);
        FileSystem fs;
        try {
            fs = getFileSystem(URI.create(SCHEME + ":" + archivePart));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("归档 URI 解析失败：" + uri, e);
        }
        return fs.getPath(inner);
    }

    @Override
    public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                                              FileAttribute<?>... attrs) throws IOException {
        return toFs(path).newByteChannel(path, options, attrs);
    }

    @Override
    public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
            throws IOException {
        return toFs(dir).newDirectoryStream(dir, filter);
    }

    @Override
    public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
        toFs(dir).createDirectory(dir, attrs);
    }

    @Override
    public void delete(Path path) throws IOException {
        toFs(path).delete(path);
    }

    @Override
    public void copy(Path source, Path target, CopyOption... options) throws IOException {
        toFs(source).copy(source, target, options);
    }

    @Override
    public void move(Path source, Path target, CopyOption... options) throws IOException {
        toFs(source).move(source, target, options);
    }

    @Override
    public boolean isSameFile(Path path, Path path2) throws IOException {
        return toFs(path).isSameFile(path, path2);
    }

    @Override
    public boolean isHidden(Path path) {
        return false;
    }

    @Override
    public FileStore getFileStore(Path path) {
        return toFs(path).getFileStore();
    }

    @Override
    public void checkAccess(Path path, AccessMode... modes) throws IOException {
        toFs(path).checkAccess(path, modes);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
        return toFs(path).getFileAttributeView(path, type);
    }

    @Override
    public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
            throws IOException {
        return toFs(path).readAttributes(path, type);
    }

    @Override
    public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
            throws IOException {
        return toFs(path).readAttributes(path, attributes);
    }

    @Override
    public void setAttribute(Path path, String attribute, Object value, LinkOption... options)
            throws IOException {
        toFs(path).setAttribute(path, attribute, value);
    }

    /**
     * 文件系统关闭后从登记表摘除（进程内下一次重开同归档即可再建文件系统）。
     */
    void unregister(Path archive) {
        synchronized (FILESYSTEMS) {
            FILESYSTEMS.remove(archive);
        }
    }

    private static ChuaZipFileSystem toFs(Path path) {
        if (!(path instanceof ChuaZipPath)) {
            throw new UnsupportedOperationException("不是本提供者的路径：" + path);
        }
        return ((ChuaZipPath) path).getFileSystem();
    }

    /**
     * 解析 {@code zip:file:///...} 或 {@code zip:/...} 形态的归档路径（'!' 之后是归档内路径，忽略）。
     */
    private static Path parseArchive(URI uri) {
        Objects.requireNonNull(uri, "uri");
        if (!SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("不是 " + SCHEME + " scheme：" + uri);
        }
        String ssp = uri.getSchemeSpecificPart();
        int bang = ssp.indexOf('!');
        String archivePart = bang >= 0 ? ssp.substring(0, bang) : ssp;
        if (archivePart.startsWith("file:")) {
            return Path.of(URI.create(archivePart));
        }
        if (archivePart.startsWith("/") || archivePart.isEmpty()) {
            return Path.of(archivePart);
        }
        throw new IllegalArgumentException("zip URI 必须指向本地文件（file: 或 / 开头）：" + uri);
    }

    /**
     * 提供 {@literal null} 安全的环境值读取。
     */
    static String envString(Map<String, ?> env, String key) {
        Object value = env.get(key);
        return value == null ? null : value.toString();
    }

    static boolean envBoolean(Map<String, ?> env, String key, boolean defaultValue) {
        Object value = env.get(key);
        if (value == null) {
            return defaultValue;
        }
        return value instanceof Boolean ? (Boolean) value : Boolean.parseBoolean(value.toString());
    }

    static int envInt(Map<String, ?> env, String key, int defaultValue) {
        Object value = env.get(key);
        if (value == null) {
            return defaultValue;
        }
        return value instanceof Number ? ((Number) value).intValue() : Integer.parseInt(value.toString());
    }

    static long envLong(Map<String, ?> env, String key, long defaultValue) {
        Object value = env.get(key);
        if (value == null) {
            return defaultValue;
        }
        return value instanceof Number ? ((Number) value).longValue() : Long.parseLong(value.toString());
    }

    static boolean containsOption(Set<? extends OpenOption> options, OpenOption option) {
        return options != null && options.contains(option);
    }
}
