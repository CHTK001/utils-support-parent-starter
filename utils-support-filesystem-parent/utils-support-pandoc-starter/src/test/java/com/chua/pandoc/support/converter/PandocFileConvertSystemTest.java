package com.chua.pandoc.support.converter;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：Pandoc 转换器。
 *
 * <p>真实转换需要本机安装 pandoc，本用例只验证路由判定（大小写不敏感）。</p>
 */
class PandocFileConvertSystemTest {

    @Test
    void spiDiscoveryExposesPandocConverter() {
        ServiceProvider<FileConvertSystem> provider = ServiceProvider.of(FileConvertSystem.class);
        assertTrue(provider.getExtensions().contains("PANDOC"),
                "SPI 必须暴露 PANDOC，实际 " + provider.getExtensions());
        FileConvertSystem converter = provider.getExtension("pandoc");
        assertNotNull(converter);
        assertEquals(PandocFileConvertSystem.class, converter.getClass());
    }

    @Test
    void supportsDeclaredSourceAndTargetSets() {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension("pandoc");
        assertNotNull(converter);
        assertTrue(converter.isSupported("docx", "pdf"));
        assertTrue(converter.isSupported("md", "html"));
        assertTrue(converter.isSupported("MD", "HTML"), "判定大小写不敏感");
        assertFalse(converter.isSupported("docx", "docx"), "同格式不构成转换");
        assertFalse(converter.isSupported("zzz", "pdf"), "未知源格式必须拒绝");
        assertFalse(converter.isSupported("docx", "zzz"), "未知目标格式必须拒绝");
        assertFalse(converter.isSupported(null, "pdf"), "null 源必须拒绝");
    }
}
