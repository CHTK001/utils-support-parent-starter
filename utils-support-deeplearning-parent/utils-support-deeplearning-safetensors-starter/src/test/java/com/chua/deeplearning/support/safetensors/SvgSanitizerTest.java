package com.chua.deeplearning.support.safetensors;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SvgSanitizer} 门户测试。
 *
 * <p>Qwen-SVG 生成的 SVG 是可执行内容，净化结果直接决定前端能否安全渲染；
 * 这里按「业务结论」断言：危险内容必须消失、绘制/动画/音频元素必须保留、
 * 残缺输出必须拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SvgSanitizerTest {

    /**
     * 绘制、动画、音频数据元素必须原样保留。
     */
    @Test
    void keepsDrawingAndAudioElements() {
        String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\">"
                + "<path d=\"M0 0 L10 10\"/><text x=\"1\" y=\"2\">hi</text>"
                + "<animateTransform attributeName=\"transform\" type=\"rotate\" dur=\"1s\"/>"
                + "<cosine at=\"0.1s\" gainOffsetDb=\"-20\" bins=\"50:-9\"/><band at=\"0.1s\"/>"
                + "</svg>";
        String out = SvgSanitizer.sanitize(svg);
        assertTrue(out.contains("<path"));
        assertTrue(out.contains("<text"));
        assertTrue(out.contains("<animateTransform"));
        assertTrue(out.contains("<cosine"));
        assertTrue(out.contains("<band"));
    }

    /**
     * 脚本块必须整块删除。
     */
    @Test
    void dropsScriptBlocks() {
        String out = SvgSanitizer.sanitize(
                "<svg xmlns=\"x\"><script>alert(1)</script><path d=\"M0 0\"/></svg>");
        assertFalse(out.toLowerCase().contains("script"));
        assertTrue(out.contains("<path"));
    }

    /**
     * 内联事件处理器必须删除。
     */
    @Test
    void dropsInlineEventHandlers() {
        String out = SvgSanitizer.sanitize(
                "<svg xmlns=\"x\"><path d=\"M0 0\" onload=\"alert(1)\" onclick='x()'/></svg>");
        assertFalse(out.toLowerCase().contains("onload"));
        assertFalse(out.toLowerCase().contains("onclick"));
        assertTrue(out.contains("<path"));
    }

    /**
     * javascript: 协议必须清除。
     */
    @Test
    void dropsJavascriptUrl() {
        String out = SvgSanitizer.sanitize(
                "<svg xmlns=\"x\"><a href=\"javascript:alert(1)\"><path d=\"M0 0\"/></a></svg>");
        assertFalse(out.toLowerCase().contains("javascript:"));
        assertFalse(out.toLowerCase().contains("href="));
        assertFalse(out.contains("alert(1)"));
    }

    /**
     * 外部站点引用必须清除，避免资源外带。
     */
    @Test
    void dropsExternalUrl() {
        String out = SvgSanitizer.sanitize(
                "<svg xmlns=\"x\"><image href=\"https://evil.example/a.png\"/><path d=\"M0 0\"/></svg>");
        assertFalse(out.contains("https://evil.example"));
        assertFalse(out.toLowerCase().contains("href="));
        assertTrue(out.contains("<path"));
    }

    /**
     * foreignObject 可承载 HTML，必须整块删除。
     */
    @Test
    void dropsForeignObject() {
        String out = SvgSanitizer.sanitize(
                "<svg xmlns=\"x\"><foreignObject><div>html</div></foreignObject><path d=\"M0 0\"/></svg>");
        assertFalse(out.toLowerCase().contains("foreignobject"));
        assertTrue(out.contains("<path"));
    }

    /**
     * 前后带解释性文字时，只取完整的 SVG 文档。
     */
    @Test
    void extractsSvgDocument() {
        String out = SvgSanitizer.sanitize("here:\n<svg xmlns=\"x\"><path d=\"M0 0\"/></svg>\nthanks");
        assertEquals("<svg xmlns=\"x\"><path d=\"M0 0\"/></svg>", out);
    }

    /**
     * 没有 SVG 根、空白或 null 一律拒绝，不允许把残缺内容当结果。
     */
    @Test
    void rejectsUnusableOutput() {
        assertThrows(IllegalArgumentException.class, () -> SvgSanitizer.sanitize("no svg here"));
        assertThrows(IllegalArgumentException.class, () -> SvgSanitizer.sanitize("   "));
        assertThrows(IllegalArgumentException.class, () -> SvgSanitizer.sanitize(null));
    }

    /**
     * 被截断的 SVG（有开始无结束）必须拒绝。
     */
    @Test
    void rejectsTruncatedSvg() {
        assertThrows(IllegalArgumentException.class,
                () -> SvgSanitizer.sanitize("<svg xmlns=\"x\"><path d=\"M0 0\""));
    }

    /**
     * 净化是幂等的：二次净化结果不变。
     */
    @Test
    void isIdempotent() {
        String once = SvgSanitizer.sanitize(
                "<svg xmlns=\"x\"><script>a()</script><path d=\"M0 0\" onclick=\"b()\"/></svg>");
        assertEquals(once, SvgSanitizer.sanitize(once));
    }
}
