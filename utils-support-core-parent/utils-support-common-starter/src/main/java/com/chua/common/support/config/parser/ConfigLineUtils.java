package com.chua.common.support.config.parser;

/**
 * 配置行级解析原语（本包内共用）。
 * <p>
 * INI / dotenv 这类「逐行键值」格式共用同一套扫描规则：成对引号区间、引号感知的分隔符定位、
 * 行内注释、去引号与转义解码、行尾续行判定。这些规则只保留这一份实现，
 * 避免各解析器各写一遍后行为漂移（例如只有其中一个支持引号内的注释符）。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ConfigLineUtils {

    /**
     * 转义（兼续行，由调用方决定语义）
     */
    static final char ESCAPE = '\\';

    /**
     * 禁止实例化
     */
    private ConfigLineUtils() {
    }

    /**
     * 判断是否为引号字符。
     *
     * @param c 字符
     * @return 单引号或双引号返回 true
     */
    static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }

    /**
     * 跳过一个引号区间，返回配对结束引号的下标。
     *
     * @param text  文本
     * @param start 起始引号下标
     * @return 配对结束引号的下标；未闭合时返回文本末尾下标
     */
    static int skipQuoted(String text, int start) {
        char quote = text.charAt(start);
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ESCAPE) {
                i++;
                continue;
            }
            if (c == quote) {
                return i;
            }
        }
        return text.length() - 1;
    }

    /**
     * 定位分隔符在引号之外第一次出现的位置。
     *
     * @param line       整行文本
     * @param separators 候选分隔符（按调用方语义排列）
     * @return 第一个分隔符下标；不存在时返回 -1
     */
    static int indexOfSeparator(String line, char... separators) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (isQuote(c)) {
                i = skipQuoted(line, i);
                continue;
            }
            for (char separator : separators) {
                if (c == separator) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 去掉行内注释并 trim 两端空白（引号内的注释符不生效）。
     * <p>
     * 注释符只有出现在行首或<b>紧随空白</b>时才生效，因此 {@code url=http://a/b#c} 不会被截断。
     * </p>
     *
     * @param rawValue        分隔符之后的原始文本
     * @param commentPrefixes 注释起始字符集合
     * @return 去注释后的值文本
     */
    static String stripInlineComment(String rawValue, String commentPrefixes) {
        for (int i = 0; i < rawValue.length(); i++) {
            char c = rawValue.charAt(i);
            if (isQuote(c)) {
                i = skipQuoted(rawValue, i);
                continue;
            }
            boolean commentStart = commentPrefixes.indexOf(c) >= 0
                    && (i == 0 || Character.isWhitespace(rawValue.charAt(i - 1)));
            if (commentStart) {
                return rawValue.substring(0, i).trim();
            }
        }
        return rawValue.trim();
    }

    /**
     * 去掉成对包裹的引号并解码转义。
     *
     * @param text 文本
     * @return 去引号后的文本；引号未成对时原样返回
     */
    static String unquote(String text) {
        return unquote(text, true);
    }

    /**
     * 去掉成对包裹的引号，按需解码转义。
     *
     * @param text         文本
     * @param decodeEscapes 是否解码反斜杠转义（单引号字面量传 false）
     * @return 去引号后的文本；引号未成对时原样返回
     */
    static String unquote(String text, boolean decodeEscapes) {
        if (text.length() < 2) {
            return text;
        }
        char quote = text.charAt(0);
        if (!isQuote(quote) || skipQuoted(text, 0) != text.length() - 1) {
            return text;
        }
        String inner = text.substring(1, text.length() - 1);
        return decodeEscapes ? unescape(inner) : inner;
    }

    /**
     * 解码引号包裹值中的转义序列；未知转义原样保留。
     *
     * @param text 引号内部文本
     * @return 解码后的文本
     */
    static String unescape(String text) {
        if (text.indexOf(ESCAPE) < 0) {
            return text;
        }
        StringBuilder builder = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ESCAPE || i + 1 >= text.length()) {
                builder.append(c);
                continue;
            }
            char escaped = text.charAt(++i);
            switch (escaped) {
                case 'n':
                    builder.append('\n');
                    break;
                case 'r':
                    builder.append('\r');
                    break;
                case 't':
                    builder.append('\t');
                    break;
                case 'b':
                    builder.append('\b');
                    break;
                case 'f':
                    builder.append('\f');
                    break;
                case 'u':
                    i = appendUnicode(builder, text, i);
                    break;
                case '\\':
                case '"':
                case '\'':
                    builder.append(escaped);
                    break;
                default:
                    builder.append(ESCAPE).append(escaped);
                    break;
            }
        }
        return builder.toString();
    }

    /**
     * 判断行尾是否为续行符（不被转义的单个反斜杠）。
     *
     * @param line 整行文本
     * @return 需要续接下一行时返回 true
     */
    static boolean endsWithContinuation(String line) {
        int count = 0;
        for (int i = line.length() - 1; i >= 0 && line.charAt(i) == ESCAPE; i--) {
            count++;
        }
        return (count & 1) == 1;
    }

    /**
     * 解码反斜杠加四位十六进制字符。
     *
     * @param builder 输出缓冲
     * @param text    引号内部文本
     * @param index   {@code u} 所在下标
     * @return 已消费的最后一个字符下标
     */
    private static int appendUnicode(StringBuilder builder, String text, int index) {
        int end = index + 5;
        if (end > text.length()) {
            builder.append(ESCAPE).append('u');
            return index;
        }
        String hex = text.substring(index + 1, end);
        try {
            builder.append((char) Integer.parseInt(hex, 16));
        } catch (NumberFormatException e) {
            builder.append(ESCAPE).append('u').append(hex);
        }
        return end - 1;
    }
}
