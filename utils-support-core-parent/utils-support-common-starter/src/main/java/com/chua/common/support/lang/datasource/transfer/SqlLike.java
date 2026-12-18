package com.chua.common.support.lang.datasource.transfer;

/**
 * SQL {@code LIKE} 模式与正则的互转。
 *
 * <p>目标语言没有 {@code LIKE} 时（如 Cypher 的 {@code =~}）统一在这里换算，
 * 不允许各引擎/连接器各写一份：{@code %} → {@code .*}、{@code _} → {@code .}、
 * 其余正则元字符转义，并锚定全串。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SqlLike {

    /**
     * 工具类，禁止实例化。
     */
    private SqlLike() {
    }

    /**
     * 把 SQL LIKE 模式翻译成锚定全串的正则。
     *
     * @param pattern SQL LIKE 模式，可为 null
     * @return 正则字符串；null 输入返回不可能匹配的正则，保证行为可预期
     */
    public static String toRegex(String pattern) {
        if (pattern == null) {
            return "(?!x)x";
        }
        StringBuilder sb = new StringBuilder("(?s)^");
        for (int i = 0; i < pattern.length(); i++) {
            char ch = pattern.charAt(i);
            switch (ch) {
                case '%':
                    sb.append(".*");
                    break;
                case '_':
                    sb.append('.');
                    break;
                default:
                    if ("\\^$.|?*+()[]{}".indexOf(ch) >= 0) {
                        sb.append('\\');
                    }
                    sb.append(ch);
            }
        }
        sb.append("$");
        return sb.toString();
    }
}
