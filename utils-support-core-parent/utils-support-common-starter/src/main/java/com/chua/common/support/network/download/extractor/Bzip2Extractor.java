package com.chua.common.support.network.download.extractor;

import com.chua.common.support.network.download.extractor.bzip2.Bzip2InputStream;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * bzip2（.bz2）单文件解压器：解出「去掉 .bz2 后缀」的文件。
 *
 * <p>解码由自研 {@link Bzip2InputStream} 完成（纯 JDK，不含压缩方向）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("bz2")
public class Bzip2Extractor implements Extractor {

    @Override
    public String[] supportedExtensions() {
        return new String[]{".bz2"};
    }

    @Override
    public boolean extract(File sourceFile, File targetDir) {
        if (sourceFile == null || !sourceFile.exists()) {
            log.error("源文件不存在：{}", sourceFile);
            return false;
        }
        if (!targetDir.exists()) {
            targetDir.mkdirs();
        }
        String name = sourceFile.getName();
        String baseName = name.toLowerCase().endsWith(".bz2") ? name.substring(0, name.length() - 4) : name;
        File outFile = new File(targetDir, baseName);
        // 流要分层开在 try-with-resources 里：Bzip2InputStream 构造失败时也必须关掉底层文件句柄
        try (BufferedInputStream raw = new BufferedInputStream(new FileInputStream(sourceFile));
             FileOutputStream output = new FileOutputStream(outFile);
             Bzip2InputStream input = new Bzip2InputStream(raw)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) > 0) {
                output.write(buffer, 0, read);
            }
            log.info("bzip2 解压完成：{} -> {}", name, outFile.getAbsolutePath());
            return true;
        } catch (IOException e) {
            log.error("bzip2 解压失败：{}", name, e);
            return false;
        }
    }
}
