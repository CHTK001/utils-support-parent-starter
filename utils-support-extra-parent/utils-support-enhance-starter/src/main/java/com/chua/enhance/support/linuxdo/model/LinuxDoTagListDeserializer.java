package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Linux.do 标签列表反序列化器。
 *
 * <p>不同站点版本的标签形态不一致：标准 Discourse 返回字符串数组，Linux.do 返回
 * {@code [{"id":1,"name":"ssl","slug":"ssl"}]} 对象数组，且某些主题的 {@code tags}
 * 字段是单个对象而不是数组。本反序列化器统一兼容三种形态，并归一为
 * {@link LinuxDoTag} 列表。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class LinuxDoTagListDeserializer extends JsonDeserializer<List<LinuxDoTag>> {

    /**
     * 反序列化标签列表。
     *
     * @param parser 解析器
     * @param ctxt   上下文
     * @return 标签列表
     * @throws IOException 解析失败
     */
    @Override
    public List<LinuxDoTag> deserialize(JsonParser parser, DeserializationContext ctxt) throws IOException {
        JsonNode node = parser.getCodec().readTree(parser);
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<LinuxDoTag> tags = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                addTag(tags, item);
            }
        } else {
            addTag(tags, node);
        }
        return List.copyOf(tags);
    }

    /**
     * 归一化单个标签节点（字符串 / 对象）。
     *
     * @param output 输出列表
     * @param node   节点
     */
    private static void addTag(List<LinuxDoTag> output, JsonNode node) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isTextual()) {
            String text = node.asText();
            if (text != null && !text.isBlank()) {
                output.add(new LinuxDoTag(0L, text, null, 0, null));
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        long id = node.path("id").asLong(0L);
        String name = textOrNull(node, "name");
        if (name == null) {
            name = textOrNull(node, "text");
        }
        String slug = textOrNull(node, "slug");
        int topicCount = node.has("topic_count") ? node.path("topic_count").asInt(0) : node.path("count").asInt(0);
        String description = textOrNull(node, "description");
        output.add(new LinuxDoTag(id, name == null ? "" : name, slug, topicCount, description));
    }

    /**
     * 读取非空文本字段。
     *
     * @param node 节点
     * @param name 字段名
     * @return 文本或 null
     */
    private static String textOrNull(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isEmpty() ? null : text;
    }
}
