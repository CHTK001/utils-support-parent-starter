package com.chua.html.support;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：Aspose HTML 转换器。
 */
class HtmlConvertFileSystemTest {

    @Test
    void spiDiscoveryExposesHtmlConverter() {
        ServiceProvider<FileConvertSystem> provider = ServiceProvider.of(FileConvertSystem.class);
        assertTrue(provider.getExtensions().contains("ASPOSE-HTML"),
                "SPI 必须暴露 ASPOSE-HTML，实际 " + provider.getExtensions());
        FileConvertSystem converter = provider.getExtension("aspose-html");
        assertNotNull(converter);
        assertEquals(HtmlConvertFileSystem.class, converter.getClass());
    }

    @Test
    void onlyHtmlTargetIsAccepted() {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension("aspose-html");
        assertNotNull(converter);
        assertTrue(converter.isSupported("html", "html"));
        assertTrue(converter.isSupported("md", "html"), "markdown 源可转 html");
        assertTrue(converter.isSupported("epub", "html"));
        assertFalse(converter.isSupported("pdf", "html"), "pdf 源不在支持列表");
        assertFalse(converter.isSupported("html", "pdf"), "本实现只产出 html");
        assertFalse(converter.isSupported(null, "html"), "null 源必须拒绝");
    }
}
