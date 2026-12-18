package com.chua.common.support.network.download.extractor;

import com.chua.common.support.network.download.extractor.bzip2.Bzip2InputStream;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * TAR.BZ2 解压器：bzip2 解压后交给 {@link TarSupport} 解析 ustar，一次解到条目。
 *
 * <p>覆盖 {@code .tar.bz2} / {@code .tbz2} / {@code .tbz}（Linux 发行版常见组合）。
 * 解码由自研 {@link Bzip2InputStream} 完成，纯 JDK。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi({"tar.bz2", "tbz2", "tbz"})
public class TarBz2Extractor implements Extractor {

    @Override
    public String[] supportedExtensions() {
        return new String[]{".tar.bz2", ".tbz2", ".tbz"};
    }

    @Override
    public boolean extract(File sourceFile, File targetDir) {
        if (log.isDebugEnabled()) {
            log.debug("开始解压 TAR.BZ2 文件：{} -> {}", sourceFile.getName(), targetDir.getAbsolutePath());
        }
        try (BufferedInputStream raw = new BufferedInputStream(new FileInputStream(sourceFile));
             Bzip2InputStream bz2 = new Bzip2InputStream(raw)) {
            TarSupport.extractTar(bz2, targetDir);
            if (log.isDebugEnabled()) {
                log.debug("TAR.BZ2 文件解压成功：{}", sourceFile.getName());
            }
            return true;
        } catch (IOException | RuntimeException e) {
            log.error("解压 TAR.BZ2 文件失败：{}", sourceFile.getName(), e);
            return false;
        }
    }
}
