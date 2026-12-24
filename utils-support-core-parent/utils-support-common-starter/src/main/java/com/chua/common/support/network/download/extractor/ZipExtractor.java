package com.chua.common.support.network.download.extractor;

import com.chua.common.support.network.download.extractor.zip.ZipEntryMeta;
import com.chua.common.support.network.download.extractor.zip.ZipReader;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * ZIP 压缩文件提取器（自研实现，纯 JDK）
 *
 * <p>本类是 {@link Extractor} SPI 的 {@code zip} 实现，解压内核在
 * {@link com.chua.common.support.network.download.extractor.zip} 包里：store/deflate、
 * ZipCrypto 与 WinZip AES 密码、Zip64 读取、分卷归档，全部由 JDK 完成，**不引任何三方压缩库**。
 * 写入侧（压缩等级、密码、分卷）见 {@link com.chua.common.support.network.download.extractor.zip.ZipWriter}。</p>
 *
 * <p>安全口径：解压前对所有条目做 Zip Slip 路径逃逸校验（含绝对路径与反斜杠形式），
 * 任一条目越界整体拒绝；条目数超过 {@value #MAX_ENTRIES} 按 zip 炸弹拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("zip")
public class ZipExtractor implements Extractor {

    /**
     * 单个 ZIP 允许的最大条目数（防 zip 炸弹）。
     */
    private static final int MAX_ENTRIES = 5000;

    /**
     * 条目拷贝缓冲大小。
     */
    private static final int BUFFER_SIZE = 8192;

    /**
     * 获取支持的扩展名列表。
     */
    @Override
    public String[] supportedExtensions() {
        return new String[]{".zip"};
    }

    /**
     * 从源 ZIP 解压到目标目录（无密码）。
     */
    @Override
    public boolean extract(File sourceFile, File targetDir) {
        return extract(sourceFile, targetDir, null);
    }

    /**
     * 从源 ZIP 解压到目标目录（可带密码）。
     *
     * @param sourceFile 源 ZIP（可以是分卷的 {@code .zip}，自动识别 {@code .z01..zNN}）
     * @param targetDir  目标目录
     * @param password   密码（ZipCrypto / WinZip AES），{@code null} 表示无密码
     * @return 是否解压成功
     */
    public boolean extract(File sourceFile, File targetDir, String password) {
        if (sourceFile == null || !sourceFile.exists()) {
            log.error("源文件不存在：{}", sourceFile);
            return false;
        }
        if (targetDir == null) {
            log.error("目标目录为空：{}", sourceFile.getName());
            return false;
        }
        Path targetPath = Paths.get(targetDir.getAbsolutePath()).normalize();
        try {
            Files.createDirectories(targetPath);
        } catch (IOException e) {
            log.error("创建目标目录失败：{}", targetDir, e);
            return false;
        }

        try (ZipReader reader = new ZipReader(sourceFile)) {
            List<ZipEntryMeta> entries = reader.entries();
            if (entries.size() > MAX_ENTRIES) {
                log.error("ZIP 条目数超过上限 {}，拒绝解压：{}", MAX_ENTRIES, sourceFile.getName());
                return false;
            }
            for (ZipEntryMeta entry : entries) {
                String entryName = entry.name();
                if (entryName == null || entryName.isEmpty() || entryName.indexOf('\0') >= 0
                        || entryName.matches("^[A-Za-z]:.*")
                        || (File.separatorChar == '\\' && entryName.indexOf(':') >= 0)) {
                    log.error("ZIP 条目路径非法，拒绝解压：{}", entryName);
                    return false;
                }
                // 越界校验统一按「可移植路径」进行：ZIP 规范用 '/'，但 Windows 上 '\' 也是分隔符。
                // 只按当前平台分隔符解析时，Linux 会把 "..\evil" 当成一个普通文件名而放行，
                // 同一个压缩包拿到 Windows 就变成目录穿越。校验用替换后的名字，落盘仍用原名。
                String portableName = entryName.replace('\\', '/');
                Path entryPath;
                try {
                    entryPath = targetPath.resolve(portableName).normalize();
                } catch (java.nio.file.InvalidPathException e) {
                    log.error("ZIP 条目路径非法，拒绝解压：{}", entryName);
                    return false;
                }
                if (!entryPath.startsWith(targetPath)) {
                    log.error("ZIP 条目路径越出目标目录，拒绝解压：{} -> {}", entryName, entryPath);
                    return false;
                }
            }

            for (ZipEntryMeta entry : entries) {
                Path entryPath = targetPath.resolve(entry.name()).normalize();
                if (entry.directory()) {
                    Files.createDirectories(entryPath);
                    continue;
                }
                Path parent = entryPath.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (InputStream input = reader.open(entry, password);
                     OutputStream output = Files.newOutputStream(entryPath)) {
                    byte[] buffer = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }
                }
            }

            log.info("ZIP 解压完成：{} -> {}", sourceFile.getName(), targetDir.getAbsolutePath());
            return true;
        } catch (IOException e) {
            log.error("ZIP 解压失败：{}", sourceFile.getName(), e);
            return false;
        }
    }
}
