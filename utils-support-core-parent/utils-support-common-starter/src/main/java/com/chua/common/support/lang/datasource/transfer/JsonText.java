package com.chua.common.support.lang.datasource.transfer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 最小 JSON 读写工具，供「目标语言是 JSON 文档」的转换器使用（Solr 更新文档、Elasticsearch DSL）。
 *
 * <p>为什么不直接用业务模块里的 Jackson：转换器要保证同一份实现既能生成也能反向解析，
 * 且不能把 JSON 库版本差异带进转换语义。本工具只处理 JSON 的标准子集：
 * 对象、数组、字符串、数字、布尔、null；不接受注释、单引号、尾逗号。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class JsonText {

    /**
     * 工具类，禁止实例化。
     */
    private JsonText() {
    }

    /**
     * 解析 JSON 文本。
     *
     * @param text JSON 文本
     * @return 对象（{@code Map}/{@code List}/{@code String}/{@code Long}/{@code Double}/{@code Boolean}/null）
     */
    public static Object parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("JSON 文本不能为空");
        }
        Parser parser = new Parser(text);
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (!parser.eof()) {
            throw new IllegalArgumentException("JSON 尾部存在多余内容，位置 " + parser.pos);
        }
        return value;
    }

    /**
     * 解析 JSON 对象。
     *
     * @param text JSON 文本
     * @return 有序映射
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        Object value = parse(text);
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("JSON 不是对象: " + abbreviate(text));
        }
        return (Map<String, Object>) value;
    }

    /**
     * 序列化 JSON 值。
     *
     * @param value 值（{@code Map}/{@code Iterable}/数组/{@code String}/{@code Number}/{@code Boolean}/null）
     * @return JSON 文本
     */
    public static String write(Object value) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, value);
        return sb.toString();
    }

    /**
     * 递归写出。
     *
     * @param sb    输出
     * @param value 值
     */
    @SuppressWarnings("unchecked")
    private static void writeValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof String text) {
            writeString(sb, text);
            return;
        }
        if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            sb.append('{');
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (index++ > 0) {
                    sb.append(',');
                }
                writeString(sb, String.valueOf(entry.getKey()));
                sb.append(':');
                writeValue(sb, entry.getValue());
            }
            sb.append('}');
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            sb.append('[');
            int index = 0;
            for (Object item : iterable) {
                if (index++ > 0) {
                    sb.append(',');
                }
                writeValue(sb, item);
            }
            sb.append(']');
            return;
        }
        if (value.getClass().isArray()) {
            sb.append('[');
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                writeValue(sb, java.lang.reflect.Array.get(value, i));
            }
            sb.append(']');
            return;
        }
        writeString(sb, String.valueOf(value));
    }

    /**
     * 写出 JSON 字符串。
     *
     * @param sb   输出
     * @param text 文本
     */
    private static void writeString(StringBuilder sb, String text) {
        sb.append('"');
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }

    /**
     * 截断长文本用于报错。
     *
     * @param text 文本
     * @return 截断文本
     */
    private static String abbreviate(String text) {
        String normalized = text.replace('\n', ' ').trim();
        return normalized.length() <= 120 ? normalized : normalized.substring(0, 117) + "...";
    }

    /**
     * 递归下降解析器。
     */
    private static final class Parser {

        /**
         * 输入。
         */
        private final String input;

        /**
         * 位置。
         */
        private int pos;

        /**
         * 构造解析器。
         *
         * @param input 输入
         */
        Parser(String input) {
            this.input = input;
        }

        /**
         * 是否到末尾。
         *
         * @return 到末尾返回 true
         */
        boolean eof() {
            return pos >= input.length();
        }

        /**
         * 解析值。
         *
         * @return 值
         */
        Object parseValue() {
            skipWhitespace();
            if (eof()) {
                throw new IllegalArgumentException("JSON 意外结束");
            }
            char ch = input.charAt(pos);
            return switch (ch) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> parseNumber();
            };
        }

        /**
         * 解析对象。
         *
         * @return 映射
         */
        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++;
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue();
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect('}');
                return map;
            }
        }

        /**
         * 解析数组。
         *
         * @return 列表
         */
        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            pos++;
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect(']');
                return list;
            }
        }

        /**
         * 解析字符串。
         *
         * @return 字符串
         */
        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (!eof()) {
                char ch = input.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch != '\\') {
                    sb.append(ch);
                    continue;
                }
                if (eof()) {
                    break;
                }
                char escaped = input.charAt(pos++);
                switch (escaped) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (pos + 4 > input.length()) {
                            throw new IllegalArgumentException("JSON Unicode 转义不完整");
                        }
                        sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> throw new IllegalArgumentException("非法 JSON 转义: \\" + escaped);
                }
            }
            throw new IllegalArgumentException("JSON 字符串未闭合");
        }

        /**
         * 解析数字。
         *
         * @return 数字
         */
        private Object parseNumber() {
            int start = pos;
            while (!eof() && "+-.eE0123456789".indexOf(input.charAt(pos)) >= 0) {
                pos++;
            }
            String text = input.substring(start, pos);
            if (text.isEmpty()) {
                throw new IllegalArgumentException("非法 JSON 字符: " + input.charAt(start));
            }
            if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) {
                try {
                    return Long.parseLong(text);
                } catch (NumberFormatException ignored) {
                    // 超出 long 范围时按小数解析
                }
            }
            return Double.parseDouble(text);
        }

        /**
         * 解析字面量。
         *
         * @param keyword 关键字
         * @param value   值
         * @return 值
         */
        private Object literal(String keyword, Object value) {
            if (!input.startsWith(keyword, pos)) {
                throw new IllegalArgumentException("非法 JSON 字面量，位置 " + pos);
            }
            pos += keyword.length();
            return value;
        }

        /**
         * 跳过空白。
         */
        void skipWhitespace() {
            while (!eof() && Character.isWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        /**
         * 预读字符。
         *
         * @param expected 期望字符
         * @return 命中返回 true
         */
        private boolean peek(char expected) {
            return !eof() && input.charAt(pos) == expected;
        }

        /**
         * 断言字符。
         *
         * @param expected 期望字符
         */
        private void expect(char expected) {
            if (!peek(expected)) {
                throw new IllegalArgumentException("JSON 期望 '" + expected + "'，位置 " + pos);
            }
            pos++;
        }
    }
}
