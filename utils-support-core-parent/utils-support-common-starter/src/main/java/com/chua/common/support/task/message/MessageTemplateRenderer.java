package com.chua.common.support.task.message;

import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 消息模板占位符渲染器
 *
 * <p>消息内容与模板参数共用同一套占位符语法，两种写法等价：</p>
 * <pre>
 *   ${code}
 *   {{code}}
 * </pre>
 *
 * <p>取值来自入参变量表；变量缺失或值为空白时保留原占位符，并把变量名记入
 * {@code missing}（便于调用方提示「还缺哪些参数」）。同一文本只做一次替换，
 * 替换结果中的新占位符不会被二次展开，避免循环引用。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class MessageTemplateRenderer {

    /**
     * 支持 {@code ${name}} 与 {@code {{name}}} 两种写法
     */
    private static final Pattern VARIABLE_PATTERN = Pattern.compile(
            "\\$\\{\\s*([a-zA-Z0-9_]+)\\s*}|\\{\\{\\s*([a-zA-Z0-9_]+)\\s*}}");

    private MessageTemplateRenderer() {
    }

    /**
     * 渲染占位符（不收集缺失变量）
     *
     * @param template  模板文本，可为 {@code null}
     * @param variables 变量表，可为 {@code null}
     * @return 渲染结果；模板为 {@code null} 时原样返回
     */
    public static String render(String template, Map<String, ?> variables) {
        return render(template, variables, null);
    }

    /**
     * 渲染占位符
     *
     * @param template  模板文本，可为 {@code null}
     * @param variables 变量表，可为 {@code null}
     * @param missing   缺失变量收集器，可为 {@code null}
     * @return 渲染结果；模板为 {@code null} 时原样返回
     */
    public static String render(String template, Map<String, ?> variables, Set<String> missing) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        Matcher matcher = VARIABLE_PATTERN.matcher(template);
        StringBuilder builder = new StringBuilder(template.length());
        while (matcher.find()) {
            String name = matcher.group(1) == null ? matcher.group(2) : matcher.group(1);
            Object value = variables == null ? null : variables.get(name);
            if (value == null || String.valueOf(value).isBlank()) {
                if (missing != null) {
                    missing.add(name);
                }
                matcher.appendReplacement(builder, Matcher.quoteReplacement(matcher.group()));
            } else {
                matcher.appendReplacement(builder, Matcher.quoteReplacement(String.valueOf(value)));
            }
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    /**
     * 判断文本是否包含本项目支持的占位符
     *
     * @param text 文本
     * @return 是否包含
     */
    public static boolean containsPlaceholder(String text) {
        return text != null && !text.isEmpty() && VARIABLE_PATTERN.matcher(text).find();
    }
}
