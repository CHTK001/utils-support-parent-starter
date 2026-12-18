package com.chua.common.support.network.download.extractor;

import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;

/**
 * TAR.GZ 解压器
 *
 * <p>gunzip 后交给 {@link TarSupport} 解析 ustar（手写解析，不依赖 commons-compress）。
 * {@code order = 10} 高于 {@link GZipExtractor}：{@code .tar.gz} 同时命中「.tar.gz」与「.gz」两个实现，
 * order 保证它优先命中本类、一次解到条目；纯 {@code .gz} 仍归 {@link GZipExtractor}（只剥一层）。</p>
 *
 * @author CH
 * @version 1.0.0
 * @since 2025/11/29
 */
@Slf4j
@Spi(value = {"tar.gz", "tgz"}, order = 10)
public class TarGzExtractor implements Extractor {

    /**
     * 支持的扩展名。
     */
    @Override
    public String[] supportedExtensions() {
        return new String[]{".tar.gz", ".tgz"};
    }

    @Override
    public boolean extract(File sourceFile, File targetDir) {
        if (log.isDebugEnabled()) {
            log.debug("开始解压 TAR.GZ 文件：{} -> {}", sourceFile.getName(), targetDir.getAbsolutePath());
        }
        try (FileInputStream fis = new FileInputStream(sourceFile);
             BufferedInputStream raw = new BufferedInputStream(fis);
             GZIPInputStream gzis = new GZIPInputStream(raw)) {
            extractTar(gzis, targetDir);
            if (log.isDebugEnabled()) {
                log.debug("TAR.GZ 文件解压成功：{}", sourceFile.getName());
            }
            return true;
        } catch (Exception e) {
            log.error("解压 TAR.GZ 文件失败：{}", sourceFile.getName(), e);
            return false;
        }
    }

    /**
     * 解压已解掉外层压缩的 tar 流（tar / tar.gz / tar.bz2 共用）。
     *
     * @param inputStream tar 字节流
     * @param targetDir   目标目录
     * @throws IOException IO 异常
     */
    protected void extractTar(InputStream inputStream, File targetDir) throws IOException {
        TarSupport.extractTar(inputStream, targetDir);
    }
}
