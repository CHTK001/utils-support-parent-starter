package com.chua.aspose.support.converter;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：Aspose 三个转换器（Excel / PPT / Word）的注册与支持矩阵。
 *
 * <p>门户入口 = {@code ServiceProvider.of(FileConvertSystem.class).getExtension(name)}。
 * 真实转换需要 Aspose SDK 与许可证，本用例只验证路由判定（isSupported），不执行转换。</p>
 */
class AsposeFileConvertSystemTest {

    private static FileConvertSystem converter(String name) {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension(name);
        assertNotNull(converter, "SPI 必须提供实现: " + name);
        return converter;
    }

    @Test
    void spiDiscoveryExposesThreeAsposeConverters() {
        assertTrue(ServiceProvider.of(FileConvertSystem.class).getExtensions()
                        .containsAll(java.util.List.of("ASPOSE-EXCEL", "ASPOSE-PPT", "ASPOSE-WORD")),
                "SPI 必须同时暴露 excel/ppt/word 三个转换器");
    }

    @Test
    void excelConverterSupportsSpreadsheetConversionsOnly() {
        FileConvertSystem excel = converter("aspose-excel");
        assertEquals(AsposeExcelFileConvertSystem.class, excel.getClass());
        assertTrue(excel.isSupported("xlsx", "pdf"), "xlsx -> pdf 必须支持");
        assertTrue(excel.isSupported("csv", "html"), "csv -> html 必须支持");
        assertFalse(excel.isSupported("docx", "pdf"), "Word 源必须交给 word 转换器");
        assertFalse(excel.isSupported("xlsx", "docx"), "docx 不是 Excel 的目标格式");
    }

    @Test
    void pptConverterSupportsPresentationConversionsOnly() {
        FileConvertSystem ppt = converter("aspose-ppt");
        assertEquals(AsposePptFileConvertSystem.class, ppt.getClass());
        assertTrue(ppt.isSupported("pptx", "pdf"));
        assertTrue(ppt.isSupported("odp", "html"));
        assertFalse(ppt.isSupported("docx", "pdf"), "Word 源不得被 PPT 转换器认领");
    }

    @Test
    void wordConverterSupportsDocumentConversionsOnly() {
        FileConvertSystem word = converter("aspose-word");
        assertEquals(AsposeWordFileConvertSystem.class, word.getClass());
        assertTrue(word.isSupported("docx", "pdf"));
        assertTrue(word.isSupported("odt", "txt"));
        assertFalse(word.isSupported("xlsx", "pdf"), "Excel 源不得被 Word 转换器认领");
    }
}
