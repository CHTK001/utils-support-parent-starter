package com.chua.common.support.ai.chat;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具结果内容的解析与重编码（文本 / {@code input_image} content parts）。
 *
 * <p>{@link ChatMessage} 的工具结果内容是字符串，但上游协议可能收到结构化 content parts
 * （Responses 的 {@code function_call_output.output} 既可以是字符串，也可以是
 * {@code input_text}/{@code input_image} 数组）。本类负责把两种形态拆成
 * 「文字 + 图片」，供 {@link ToolOutputImageHandler} 决策后再编码回去。</p>
 *
 * <p>解析失败一律按纯文本处理，不做猜测：宁可少识别一张图片，也不篡改工具输出原文。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ToolOutputContent {

    /**
     * JSON 解析器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 工具内容解析结果。
     *
     * @param text   文字部分，可能为空串
     * @param images 图片部分，按原顺序
     */
    public record Parsed(String text, List<ToolOutputImageHandler.Image> images) {

        /**
         * 紧凑构造器：空值归一，列表不可变。
         */
        public Parsed {
            text = text == null ? "" : text;
            images = images == null ? List.of() : List.copyOf(images);
        }

        /**
         * 是否含图片。
         *
         * @return 含图片返回 {@code true}
         */
        public boolean hasImages() {
            return !images.isEmpty();
        }
    }

    /**
     * 工具类，禁止实例化。
     */
    private ToolOutputContent() {
    }

    /**
     * 解析工具结果内容。
     *
     * @param output 字符串（可能为 JSON 数组）或已解析的 List/Map
     * @return 解析结果，永不返回 {@code null}
     */
    public static Parsed parse(Object output) {
        if (output == null) {
            return new Parsed("", List.of());
        }
        if (output instanceof String text) {
            String trimmed = text.trim();
            if (!(trimmed.startsWith("[") && trimmed.endsWith("]"))) {
                return new Parsed(text, List.of());
            }
            try {
                return parseStructured(MAPPER.readValue(trimmed, Object.class));
            } catch (Exception ignored) {
                return new Parsed(text, List.of());
            }
        }
        return parseStructured(output);
    }

    /**
     * 把解析结果编码为 Responses content parts。
     *
     * @param parsed 解析结果
     * @return content parts，文字在前后图片按原顺序
     */
    public static List<Map<String, Object>> parts(Parsed parsed) {
        List<Map<String, Object>> parts = new ArrayList<>();
        if (parsed != null && !parsed.text().isBlank()) {
            Map<String, Object> text = new LinkedHashMap<>();
            text.put("type", "input_text");
            text.put("text", parsed.text());
            parts.add(text);
        }
        parts.addAll(imageParts(parsed == null ? List.of() : parsed.images()));
        return parts;
    }

    /**
     * 把图片编码为 {@code input_image} parts。
     *
     * @param images 图片
     * @return content parts
     */
    public static List<Map<String, Object>> imageParts(List<ToolOutputImageHandler.Image> images) {
        List<Map<String, Object>> parts = new ArrayList<>();
        if (images == null) {
            return parts;
        }
        for (ToolOutputImageHandler.Image image : images) {
            if (image == null || image.url() == null || image.url().isBlank()) {
                continue;
            }
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("type", "input_image");
            part.put("image_url", image.url());
            parts.add(part);
        }
        return parts;
    }

    /**
     * 解析结构化内容（List/Map/其它）。
     *
     * @param node 结构化节点
     * @return 解析结果
     */
    private static Parsed parseStructured(Object node) {
        if (node instanceof List<?> items) {
            StringBuilder text = new StringBuilder();
            List<ToolOutputImageHandler.Image> images = new ArrayList<>();
            for (Object item : items) {
                if (item instanceof Map<?, ?> map) {
                    appendPart(map, text, images);
                } else if (item != null) {
                    text.append(item);
                }
            }
            return new Parsed(text.toString(), images);
        }
        if (node instanceof Map<?, ?> map) {
            StringBuilder text = new StringBuilder();
            List<ToolOutputImageHandler.Image> images = new ArrayList<>();
            appendPart(map, text, images);
            return new Parsed(text.toString(), images);
        }
        return new Parsed(node == null ? "" : String.valueOf(node), List.of());
    }

    /**
     * 解析单个 content part。
     *
     * @param map    内容块
     * @param text   文字累加器
     * @param images 图片累加器
     */
    private static void appendPart(Map<?, ?> map, StringBuilder text,
                                   List<ToolOutputImageHandler.Image> images) {
        String type = str(map.get("type"));
        if ("input_image".equals(type) || "image".equals(type)) {
            String url = imageUrl(map);
            if (!url.isBlank()) {
                images.add(new ToolOutputImageHandler.Image(url, mimeOf(map, url)));
            }
            return;
        }
        String part = str(map.get("text"));
        if (part.isBlank()) {
            part = str(map.get("content"));
        }
        if (!part.isBlank()) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(part);
        }
    }

    /**
     * 取图片地址：兼容 {@code image_url} 字符串与 {@code image_url.url} 对象。
     *
     * @param map 内容块
     * @return 图片地址，取不到时为空串
     */
    private static String imageUrl(Map<?, ?> map) {
        Object raw = map.get("image_url");
        if (raw instanceof Map<?, ?> nested) {
            return str(nested.get("url"));
        }
        if (raw != null) {
            return str(raw);
        }
        return str(map.get("url"));
    }

    /**
     * 推断 MIME：显式字段优先，其次 data URI 前缀。
     *
     * @param map 内容块
     * @param url 图片地址
     * @return MIME，未知时为空串
     */
    private static String mimeOf(Map<?, ?> map, String url) {
        String mime = str(map.get("mime_type"));
        if (mime.isBlank()) {
            mime = str(map.get("mimeType"));
        }
        if (mime.isBlank() && url.startsWith("data:")) {
            int end = url.indexOf(';');
            if (end > 5) {
                mime = url.substring(5, end);
            }
        }
        return mime;
    }

    /**
     * 空安全转字符串。
     *
     * @param value 原值
     * @return 字符串，null 为空串
     */
    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
