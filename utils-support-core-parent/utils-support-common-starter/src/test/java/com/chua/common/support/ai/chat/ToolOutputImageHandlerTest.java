package com.chua.common.support.ai.chat;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ToolOutputImageHandler} 门户测试：三实现工厂与归一语义。
 *
 * <p>门户入口 = {@link ToolOutputImageHandler#create()} / {@code create(String)} /
 * {@link ToolOutputImageHandler#normalize(Context)}；断言落在「注册表、按名/系统属性选择、
 * 未知名回落默认、三种 adapt 的文字与后续图片、无图原样、null 上下文」上。
 * 系统属性用例在 {@code @AfterEach} 清理，不污染其他用例。</p>
 */
class ToolOutputImageHandlerTest {

    private static final ToolOutputImageHandler.Context WITH_IMAGES = new ToolOutputImageHandler.Context(
            "screenshot", "call-1", "截图结果",
            List.of(new ToolOutputImageHandler.Image("https://example.com/a.png", "image/png"),
                    new ToolOutputImageHandler.Image("data:image/jpeg;base64,QUJD", "image/jpeg")),
            "gpt-x");

    @AfterEach
    void clearHandlerProperty() {
        System.clearProperty(ToolOutputImageHandler.CONFIG_PROPERTY);
    }

    @Test
    void threeHandlersAreRegistered() {
        Set<String> names = ServiceProvider.of(ToolOutputImageHandler.class).getExtensions();
        assertTrue(names.contains("TEXT") && names.contains("FOLLOW-UP-USER") && names.contains("INLINE"),
                "注册表必须含三实现，实际 " + names);
        assertEquals("text", ToolOutputImageHandler.create("text").name());
        assertEquals("follow-up-user", ToolOutputImageHandler.create("follow-up-user").name());
        assertEquals("inline", ToolOutputImageHandler.create("inline").name());
        assertFalse(ToolOutputImageHandler.create("text").supportsInlineImage());
        assertFalse(ToolOutputImageHandler.create("follow-up-user").supportsInlineImage());
        assertTrue(ToolOutputImageHandler.create("inline").supportsInlineImage());
    }

    @Test
    void textHandlerReplacesImagesWithPlaceholderText() {
        ToolOutputImageHandler.Result result = ToolOutputImageHandler.create("text").adapt(WITH_IMAGES);
        assertTrue(result.text().startsWith("截图结果"), "原文必须保留: " + result.text());
        assertTrue(result.text().contains("[图片已省略"), "必须含占位标记: " + result.text());
        assertTrue(result.text().contains("image/png: https://example.com/a.png"),
                "http 图片必须带类型与地址: " + result.text());
        assertTrue(result.text().contains("base64 4 chars"),
                "data URI 不得落原文，只报长度: " + result.text());
        assertFalse(result.text().contains("QUJD"), "data URI 原文不得出现在文字里");
        assertEquals(0, result.followUpImages().size(), "text 实现不产生后续消息图片");
    }

    @Test
    void followUpHandlerMovesImagesToNextMessage() {
        ToolOutputImageHandler.Result result = ToolOutputImageHandler.create("follow-up-user").adapt(WITH_IMAGES);
        assertTrue(result.text().contains("[图片已移到下一条用户消息]"), "必须留搬走提示: " + result.text());
        assertEquals(2, result.followUpImages().size());
        assertEquals("https://example.com/a.png", result.followUpImages().get(0).url());
        assertEquals("data:image/jpeg;base64,QUJD", result.followUpImages().get(1).url());
    }

    @Test
    void inlineHandlerKeepsTextUnchanged() {
        ToolOutputImageHandler.Result result = ToolOutputImageHandler.create("inline").adapt(WITH_IMAGES);
        assertEquals("截图结果", result.text());
        assertEquals(0, result.followUpImages().size());
    }

    @Test
    void factoryFallsBackToDefaultForBlankAndUnknown() {
        assertEquals("text", ToolOutputImageHandler.create().name(), "未配置必须用默认 text");
        assertEquals("text", ToolOutputImageHandler.create(null).name());
        assertEquals("text", ToolOutputImageHandler.create("  ").name());
        assertEquals("text", ToolOutputImageHandler.create("no-such-handler").name(),
                "未知实现名必须回落默认，不得返回 null/dummy");
        assertEquals("text", ToolOutputImageHandler.create("TEXT").name(), "实现名大小写不敏感");
        System.setProperty(ToolOutputImageHandler.CONFIG_PROPERTY, "inline");
        assertEquals("inline", ToolOutputImageHandler.create().name(), "系统属性必须生效");
    }

    @Test
    void normalizeWithoutImagesReturnsTextAsIs() {
        ToolOutputImageHandler.Context noImages = new ToolOutputImageHandler.Context(
                "t", "c", "纯文本", List.of(), "m");
        ToolOutputImageHandler.Result result = ToolOutputImageHandler.normalize(noImages);
        assertEquals("纯文本", result.text());
        assertEquals(0, result.followUpImages().size());

        ToolOutputImageHandler.Result nullResult = ToolOutputImageHandler.normalize(null);
        assertEquals("", nullResult.text(), "null 上下文必须归一为空文本而不是抛错");
        assertNotNull(nullResult.followUpImages());

        // 有图走默认 text 实现（未配置系统属性时）
        ToolOutputImageHandler.Result withImages = ToolOutputImageHandler.normalize(WITH_IMAGES);
        assertTrue(withImages.text().contains("[图片已省略"), "normalize 有图时走默认 text: " + withImages.text());
    }
}
