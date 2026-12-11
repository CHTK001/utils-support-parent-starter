package com.chua.onlyoffice.support.converter;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：OnlyOffice 转换器。
 *
 * <p>真实转换需要 OnlyOffice 服务地址与凭据，本用例只验证路由判定：只认 pdf 目标。</p>
 */
class OnlyOfficeFileConvertSystemTest {

    @Test
    void spiDiscoveryExposesOnlyOfficeConverter() {
        ServiceProvider<FileConvertSystem> provider = ServiceProvider.of(FileConvertSystem.class);
        assertTrue(provider.getExtensions().contains("ONLYOFFICE"),
                "SPI 必须暴露 ONLYOFFICE，实际 " + provider.getExtensions());
        FileConvertSystem converter = provider.getExtension("onlyoffice");
        assertNotNull(converter);
        assertEquals(OnlyOfficeFileConvertSystem.class, converter.getClass());
    }

    @Test
    void onlyPdfTargetIsAccepted() {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension("onlyoffice");
        assertNotNull(converter);
        assertTrue(converter.isSupported("docx", "pdf"));
        assertTrue(converter.isSupported("pptx", "pdf"));
        assertFalse(converter.isSupported("docx", "html"), "OnlyOffice 只产出 pdf");
        assertFalse(converter.isSupported("pdf", "pdf"), "源格式不在支持列表");
    }
}
