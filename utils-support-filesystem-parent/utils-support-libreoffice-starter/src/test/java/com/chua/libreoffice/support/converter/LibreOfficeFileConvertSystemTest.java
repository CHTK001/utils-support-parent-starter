package com.chua.libreoffice.support.converter;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：LibreOffice 转换器。
 *
 * <p>真实转换需要本机安装 LibreOffice，本用例只验证路由判定。</p>
 */
class LibreOfficeFileConvertSystemTest {

    @Test
    void spiDiscoveryExposesLibreOfficeConverter() {
        ServiceProvider<FileConvertSystem> provider = ServiceProvider.of(FileConvertSystem.class);
        assertTrue(provider.getExtensions().contains("LIBREOFFICE"),
                "SPI 必须暴露 LIBREOFFICE，实际 " + provider.getExtensions());
        FileConvertSystem converter = provider.getExtension("libreoffice");
        assertNotNull(converter);
        assertEquals(LibreOfficeFileConvertSystem.class, converter.getClass());
    }

    @Test
    void supportsKnownOfficeSourcesToAnyOtherFormat() {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension("libreoffice");
        assertNotNull(converter);
        assertTrue(converter.isSupported("docx", "pdf"));
        assertTrue(converter.isSupported("xlsx", "html"));
        assertFalse(converter.isSupported("docx", "docx"), "同格式不构成转换");
        assertFalse(converter.isSupported("pdf", "docx"), "pdf 不是源格式");
    }
}
