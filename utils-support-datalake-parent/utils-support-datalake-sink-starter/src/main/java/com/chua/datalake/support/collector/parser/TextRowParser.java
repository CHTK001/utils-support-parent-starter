package com.chua.datalake.support.collector.parser;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.spi.collection.RowParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯文本行解析器：不做任何结构推断，原文一律包 {@code value}。
 *
 * <p>逐行载荷：每行（去首尾空白后非空）成一行 {@code {"value": 原文}}；
 * 整包载荷：UTF-8 文本整体一行（空包返回空列表）。需要结构化时改配 {@code json}
 * 或新增厂商 RowParser 实现，不在本类里猜测字段。</p>
 *
 * <p>SPI 别名：{@code text}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("text")
public class TextRowParser implements RowParser {

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public TextRowParser() {
    }

    @Override
    public String name() {
        return "text";
    }

    @Override
    public List<Map<String, Object>> parseLines(List<String> lines, Map<String, Object> context) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("value", line);
            rows.add(row);
        }
        return rows;
    }

    @Override
    public List<Map<String, Object>> parseWhole(byte[] payload, Map<String, Object> context) {
        if (payload == null || payload.length == 0) {
            return List.of();
        }
        String text = new String(payload, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            return List.of();
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", text);
        return List.of(row);
    }
}
