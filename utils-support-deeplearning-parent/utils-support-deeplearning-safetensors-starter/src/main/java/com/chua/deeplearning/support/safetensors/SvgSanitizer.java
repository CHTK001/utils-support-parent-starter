package com.chua.deeplearning.support.safetensors;

import com.chua.common.support.utils.StringUtils;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SVG 输出净化器。
 *
 * <p>Qwen-SVG 一类模型生成的是可执行 SVG：除了 {@code <path>}/{@code <text>}/
 * {@code <animateTransform>} 这些绘制元素，还可能带 {@code <script>}、事件属性、
 * 外链引用，甚至音频解码用的 JS。直接在浏览器里按 HTML 渲染等于执行模型输出，
 * 属于典型的脚本注入面。</p>
 *
 * <p>本类做的是**服务端保守净化**：删掉可执行与外链部分，保留绘制/动画/文本/音频数据
 * 元素。它只是第一道闸门，不是沙箱——前端仍应把结果放进
 * {@code <iframe sandbox>} 或做白名单渲染，两层一起用。</p>
 *
 * <p>净化后若连 {@code <svg>} 根都不剩，视为不可用输出并抛
 * {@link IllegalArgumentException}，避免把残缺内容当结果返回。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SvgSanitizer {

    /**
     * 整块删除的危险元素（含内容）。
     */
    private static final Pattern DANGEROUS_BLOCK = Pattern.compile(
            "<\\s*(script|foreignObject|iframe|object|embed|link|meta)\\b[^>]*>.*?<\\s*/\\s*\\1\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * 自闭合或未闭合的危险元素。
     */
    private static final Pattern DANGEROUS_ORPHAN = Pattern.compile(
            "<\\s*/?\\s*(script|foreignObject|iframe|object|embed|link|meta)\\b[^>]*>",
            Pattern.CASE_INSENSITIVE);

    /**
     * 内联事件处理器属性（onload / onclick / onbegin ...）。
     */
    private static final Pattern EVENT_HANDLER = Pattern.compile(
            "\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)",
            Pattern.CASE_INSENSITIVE);

    /**
     * 可执行或可外联的 URL 协议。
     */
    private static final Pattern SCRIPT_URL = Pattern.compile(
            "\\s+(?:href|xlink:href|src|from|to|values)\\s*=\\s*(?:\"[^\"]*(?:javascript:|data:text/html|vbscript:)[^\"]*\"|'[^']*(?:javascript:|data:text/html|vbscript:)[^']*')",
            Pattern.CASE_INSENSITIVE);

    /**
     * 指向外部站点的引用（http/https/protocol-relative），避免资源外带与请求伪造。
     */
    private static final Pattern EXTERNAL_URL = Pattern.compile(
            "\\s+(?:href|xlink:href|src)\\s*=\\s*(?:\"\\s*(?:https?:)?//[^\"]*\"|'\\s*(?:https?:)?//[^']*')",
            Pattern.CASE_INSENSITIVE);

    /**
     * CSS 里的表达式/脚本执行。
     */
    private static final Pattern CSS_EXPRESSION = Pattern.compile(
            "expression\\s*\\(|@import",
            Pattern.CASE_INSENSITIVE);

    /**
     * SVG 根元素。
     */
    private static final Pattern SVG_ROOT = Pattern.compile(
            "<svg\\b[^>]*>", Pattern.CASE_INSENSITIVE);

    /**
     * 闭合的 SVG 文档。
     */
    private static final Pattern SVG_COMPLETE = Pattern.compile(
            "<svg\\b.*?</svg>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * 工具类。
     */
    private SvgSanitizer() {
    }

    /**
     * 净化模型生成的 SVG。
     *
     * @param svg 模型原始输出
     * @return 净化后的 SVG；无法得到完整根元素时抛异常
     */
    public static String sanitize(String svg) {
        if (StringUtils.isBlank(svg)) {
            throw new IllegalArgumentException("SVG 输出为空");
        }
        String text = svg;

        // 1) 先截取完整 <svg>…</svg>，丢弃前后解释性文字
        Matcher complete = SVG_COMPLETE.matcher(text);
        if (!complete.find()) {
            throw new IllegalArgumentException("SVG 输出缺少完整的 <svg>...</svg>");
        }
        text = complete.group(0);

        // 2) 整块删除危险元素
        text = DANGEROUS_BLOCK.matcher(text).replaceAll("");
        // 3) 删除残留的孤立/自闭合危险标签
        text = DANGEROUS_ORPHAN.matcher(text).replaceAll("");
        // 4) 删除内联事件处理器
        text = EVENT_HANDLER.matcher(text).replaceAll("");
        // 5) 整属性删除可执行协议，避免残留惰性脚本字符串
        text = SCRIPT_URL.matcher(text).replaceAll("");
        // 6) 整属性删除外部站点引用
        text = EXTERNAL_URL.matcher(text).replaceAll("");
        // 7) 清除 CSS 表达式与 @import
        text = CSS_EXPRESSION.matcher(text).replaceAll("");

        if (!SVG_ROOT.matcher(text).find()) {
            throw new IllegalArgumentException("SVG 净化后未保留 <svg> 根元素");
        }
        return text;
    }
}
