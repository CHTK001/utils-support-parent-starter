package com.chua.common.support.task.lazy.converter;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonArray;
import com.chua.common.support.lang.json.JsonObject;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.lazy.LazyDataConverter;
import com.chua.common.support.task.lazy.LazyStandardData;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON 数据转换插件（SPI 名 {@code json}）：把 JSON 对象/数组文本转为一条或多条标准数据。
 *
 * <p>接受 {@code CharSequence}、{@code char[]} 或 UTF-8 {@code byte[]}；数组输入按顺序展开为
 * 多条标准数据，数组元素必须是 JSON 对象。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi("json")
public class JsonLazyDataConverter implements LazyDataConverter {

    /**
     * 插件名
     */
    private static final String NAME = "json";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean supports(Object raw) {
        if (raw instanceof byte[]) {
            return true;
        }
        if (raw instanceof char[]) {
            return true;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            return trimmed.startsWith("{") || trimmed.startsWith("[");
        }
        return false;
    }

    @Override
    public List<LazyStandardData> convert(Object raw) {
        String text = textOf(raw).trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("json 输入为空");
        }
        if (text.startsWith("[")) {
            JsonArray array = Json.getJsonArray(text);
            if (array == null) {
                throw new IllegalArgumentException("json 数组解析失败");
            }
            List<LazyStandardData> result = new ArrayList<>(array.size());
            for (Object item : array) {
                result.add(toStandard(item));
            }
            return result;
        }
        if (text.startsWith("{")) {
            JsonObject object = Json.getJsonObject(text);
            if (object == null) {
                throw new IllegalArgumentException("json 对象解析失败");
            }
            return List.of(toStandard(object));
        }
        throw new IllegalArgumentException("json 转换器只接受 JSON 对象或数组");
    }

    /**
     * 把 JSON 节点映射为标准数据。
     *
     * @param node JSON 对象节点
     * @return 标准数据
     */
    private static LazyStandardData toStandard(Object node) {
        if (!(node instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("JSON 元素必须是对象: " + node);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                fields.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return new LazyStandardData(fields);
    }

    /**
     * 提取输入文本。
     *
     * @param raw 原始输入
     * @return 文本
     */
    private static String textOf(Object raw) {
        if (raw instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        if (raw instanceof char[] chars) {
            return new String(chars);
        }
        return String.valueOf(raw);
    }
}
