package com.chua.travel.model;

import com.chua.common.support.lang.json.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 原始记录与 JSON 文本的互转（Redis 等无模式存储用）。
 *
 * <p>行像与差异整体以 JSON 存值，读回时差异项是 {@code {column,before,after}} 的 map
 * （类型信息丢失，查询只按列名判断是否变更，不影响回溯）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class TimeRawCodec {

    private TimeRawCodec() {
    }

    /**
     * 记录转 JSON。
     *
     * @param record 记录
     * @return JSON 文本
     */
    public static String toJson(TimeRawRecord record) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("seq", record.seq());
        row.put("kind", record.kind());
        row.put("sourceId", record.sourceId());
        row.put("database", record.database());
        row.put("table", record.table());
        row.put("op", record.op());
        row.put("pkHash", record.pkHash());
        row.put("before", record.before());
        row.put("after", record.after());
        row.put("changed", record.changed());
        row.put("payload", record.payload());
        row.put("eventTime", record.eventTime());
        row.put("ingestTime", record.ingestTime());
        row.put("saveTime", record.saveTime());
        row.put("expireAt", record.expireAt());
        row.put("actor", record.actor());
        row.put("traceId", record.traceId());
        row.put("position", record.position());
        row.put("tags", record.tags());
        return Json.toJson(row);
    }

    /**
     * JSON 转记录。
     *
     * @param json JSON 文本
     * @return 记录；空/非法返回 null
     */
    public static TimeRawRecord fromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> row = Json.fromJson(json);
            if (row == null || row.isEmpty()) {
                return null;
            }
            return new TimeRawRecord(
                    longOf(row.get("seq")),
                    textOf(row.get("kind")),
                    textOf(row.get("sourceId")),
                    textOf(row.get("database")),
                    textOf(row.get("table")),
                    textOf(row.get("op")),
                    textOf(row.get("pkHash")),
                    mapOf(row.get("before")),
                    mapOf(row.get("after")),
                    mapOf(row.get("changed")),
                    textOf(row.get("payload")),
                    longOf(row.get("eventTime")),
                    longOf(row.get("ingestTime")),
                    longOf(row.get("saveTime")),
                    longOf(row.get("expireAt")),
                    textOf(row.get("actor")),
                    textOf(row.get("traceId")),
                    textOf(row.get("position")),
                    tagsOf(row.get("tags")));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 取值转文本。
     *
     * @param value 原值
     * @return 文本；空返回空串
     */
    private static String textOf(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 取值转长整型。
     *
     * @param value 原值
     * @return 长整型；空/非法返回 0
     */
    private static long longOf(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    /**
     * 取值转 Map（对象形态）。
     *
     * @param value 原值
     * @return Map；非对象返回空 map
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    /**
     * 取值转字符串 Map（标签）。
     *
     * @param value 原值
     * @return Map；非对象返回空 map
     */
    private static Map<String, String> tagsOf(Object value) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : mapOf(value).entrySet()) {
            out.put(entry.getKey(), entry.getValue() == null ? null : String.valueOf(entry.getValue()));
        }
        return out;
    }

    /**
     * 拆分逗号分隔集合（保留顺序）。
     *
     * @param value 原值
     * @return 集合
     */
    public static List<String> split(String value) {
        List<String> out = new ArrayList<>();
        if (value == null || value.isBlank()) {
            return out;
        }
        for (String part : value.split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }
}
