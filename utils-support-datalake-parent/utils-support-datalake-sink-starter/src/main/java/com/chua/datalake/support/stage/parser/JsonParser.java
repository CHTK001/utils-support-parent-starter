package com.chua.datalake.support.stage.parser;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JSON 解析器。
 *
 * <p>把信封里的原始字符串（或已是 Map 的值）解析成结构化字段。参数：</p>
 * <ul>
 *   <li>{@code field} — 原始内容所在的字段名；缺省依次尝试 {@code payload}、
 *       {@code raw}、{@code data}、{@code body}</li>
 *   <li>{@code merge} — 解析结果与已有字段合并（true，默认）还是整体替换（false）</li>
 *   <li>{@code arrayKey} — 解析出 JSON 数组时挂到该字段下，缺省 {@code items}</li>
 * </ul>
 *
 * <p>解析失败返回 {@code false}（脏数据丢弃）并写入 trace；原字段在合并模式下保留，
 * 便于下游排查原始内容。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("parser-json")
public class JsonParser implements StageProcessor {

    /**
     * 未显式配置 field 时依次尝试的原始内容字段。
     */
    private static final String[] DEFAULT_FIELDS = {"payload", "raw", "data", "body"};

    @Override
    public String stage() {
        return "parser";
    }

    @Override
    public String type() {
        return "json";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            envelope.addTrace("[parser] json 跳过：信封无数据");
            return true;
        }

        String field = StageSupport.str(config, "field", null);
        Object raw;
        if (field != null) {
            raw = parsed.get(field);
        } else {
            raw = firstPresent(parsed);
            field = firstPresentKey(parsed);
        }

        if (raw == null) {
            envelope.addTrace("[parser] json 跳过：未找到原始内容字段");
            return true;
        }

        Object decoded = decode(raw);
        if (decoded == null) {
            envelope.addTrace("[parser] json 丢弃：字段 " + field + " 不是合法 JSON");
            return false;
        }

        boolean merge = StageSupport.bool(config, "merge", true);
        String arrayKey = StageSupport.str(config, "arrayKey", "items");
        Map<String, Object> result = new LinkedHashMap<>();
        if (merge) {
            result.putAll(parsed);
        }
        if (decoded instanceof Map) {
            result.putAll(asMap(decoded));
        } else if (decoded instanceof Collection) {
            result.put(arrayKey, decoded);
        } else {
            result.put(field, decoded);
        }
        envelope.setParsed(result);
        return true;
    }

    /**
     * 找到第一个存在的候选原始字段。
     *
     * @param parsed 当前数据
     * @return 值或 null
     */
    private Object firstPresent(Map<String, Object> parsed) {
        for (String candidate : DEFAULT_FIELDS) {
            Object value = parsed.get(candidate);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /**
     * 找到第一个存在的候选原始字段名。
     *
     * @param parsed 当前数据
     * @return 字段名或 null
     */
    private String firstPresentKey(Map<String, Object> parsed) {
        for (String candidate : DEFAULT_FIELDS) {
            if (parsed.get(candidate) != null) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 解析原始内容。
     *
     * @param raw 原始内容
     * @return Map / Collection / 标量；无法解析返回 null
     */
    private Object decode(Object raw) {
        if (raw instanceof Map) {
            return raw;
        }
        if (raw instanceof Collection) {
            return raw;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.startsWith("{")) {
            try {
                return Json.fromJson(text, Map.class);
            } catch (RuntimeException e) {
                return null;
            }
        }
        if (text.startsWith("[")) {
            try {
                return Json.fromJsonToList(text, Object.class);
            } catch (RuntimeException e) {
                return null;
            }
        }
        return text;
    }

    /**
     * 把任意 Map 收敛为 {@code Map<String,Object>}。
     *
     * @param value 原 Map
     * @return 字符串键 Map
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }
}
