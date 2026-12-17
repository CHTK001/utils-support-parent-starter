package com.chua.hprof.support.converter;

import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试：hprof 的三种导出（html / json / markdown）。
 *
 * <p>门户入口 = {@code ServiceProvider.of(FileConvertSystem.class).getExtension(name)}。
 * 真实转换需要一份 hprof 快照，本用例只验证路由矩阵：每个实现只认 hprof 源与自己的目标。</p>
 */
class HprofFileConvertSystemTest {

    private static FileConvertSystem converter(String name) {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension(name);
        assertNotNull(converter, "SPI 必须提供实现: " + name);
        return converter;
    }

    @Test
    void spiDiscoveryExposesThreeHprofConverters() {
        assertTrue(ServiceProvider.of(FileConvertSystem.class).getExtensions()
                        .containsAll(java.util.List.of("HPROF2HTML", "HPROF2JSON", "HPROF2MARKDOWN")),
                "SPI 必须同时暴露三种 hprof 导出器");
    }

    @Test
    void eachConverterOnlyClaimsOwnTarget() {
        FileConvertSystem html = converter("hprof2html");
        FileConvertSystem json = converter("hprof2json");
        FileConvertSystem markdown = converter("hprof2markdown");
        assertEquals(HprofToHtmlFileConvertSystem.class, html.getClass());
        assertEquals(HprofToJsonFileConvertSystem.class, json.getClass());
        assertEquals(HprofToMarkdownFileConvertSystem.class, markdown.getClass());

        assertTrue(html.isSupported("hprof", "html"));
        assertFalse(html.isSupported("hprof", "json"), "html 导出器不得认领 json");
        assertTrue(json.isSupported("hprof", "json"));
        assertFalse(json.isSupported("hprof", "html"), "json 导出器不得认领 html");
        assertTrue(markdown.isSupported("hprof", "markdown"));
        assertFalse(markdown.isSupported("hprof", "html"), "markdown 导出器不得认领 html");
        // 大小写不敏感（实现按 equalsIgnoreCase 判定）
        assertTrue(html.isSupported("HPROF", "HTML"));
        assertFalse(html.isSupported("heapdump", "html"), "非 hprof 源必须拒绝");
    }
}
