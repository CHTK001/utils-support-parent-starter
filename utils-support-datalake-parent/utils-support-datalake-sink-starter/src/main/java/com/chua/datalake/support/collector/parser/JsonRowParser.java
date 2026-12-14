package com.chua.datalake.support.collector.parser;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.spi.collection.RowParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON 行解析器（现行缺省口径）：像 JSON 才展开，否则原文包 {@code value}。
 *
 * <p>按行载荷：每行独立判定——空行跳过，像 JSON 对象则展开字段，
 * 其余（含 JSON 数组行）包 {@code {"value": 原文}}。
 * 整包载荷：JSON 数组逐元素成行、JSON 对象一行、像 JSON 的文本按上两条、
 * 其余包 {@code {"value": 原文}}；空载荷返回空列表。</p>
 *
 * <p>SPI 别名：{@code json}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("json")
public class JsonRowParser implements RowParser {

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public JsonRowParser() {
    }

    @Override
    public String name() {
        return "json";
    }

    @Override
    public List<Map<String, Object>> parseLines(List<String> lines, Map<String, Object> context) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>(lines.size());
        for (String line : lines) {
            Map<String, Object> row = toRow(line);
            if (row != null) {
                rows.add(row);
            }
        }
        return rows;
    }

    @Override
    public List<Map<String, Object>> parseWhole(byte[] payload, Map<String, Object> context) {
        if (payload == null || payload.length == 0) {
            return List.of();
        }
        return toRows(new String(payload, StandardCharsets.UTF_8));
    }

    /**
     * 一行文本转行：JSON 对象展开，否则包 value，空行返回 null。
     *
     * @param line 原始行
     * @return 行数据，空行返回 null
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> toRow(String line) {
        if (line == null) {
            return null;
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = (Map<String, Object>) Json.fromJson(trimmed, Map.class);
                if (map != null) {
                    return new LinkedHashMap<>(map);
                }
            } catch (Throwable ignored) {
                // 按纯文本处理
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", line);
        return row;
    }

    /**
     * 整包文本转行列表：数组逐元素、对象一行、其余包 value（现行 HTTP 口径）。
     *
     * @param text 整包文本
     * @return 行列表
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> toRows(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("[")) {
            try {
                List<Map<String, Object>> rows = (List<Map<String, Object>>) (List<?>) Json.fromJsonToList(trimmed, Map.class);
                if (rows != null && !rows.isEmpty()) {
                    List<Map<String, Object>> result = new ArrayList<>(rows.size());
                    for (Map<String, Object> row : rows) {
                        result.add(row == null ? Map.of() : new LinkedHashMap<>(row));
                    }
                    return result;
                }
            } catch (Throwable ignored) {
                // 按文本处理
            }
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = (Map<String, Object>) Json.fromJson(trimmed, Map.class);
                if (map != null) {
                    return List.of(new LinkedHashMap<>(map));
                }
            } catch (Throwable ignored) {
                // 按文本处理
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", text);
        return List.of(row);
    }
}
