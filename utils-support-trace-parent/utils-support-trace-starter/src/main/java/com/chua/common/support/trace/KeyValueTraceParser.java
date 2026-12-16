package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * KV / 分隔串解析器：{@code traceId=xxx;spanId=yyy;segmentId=zzz} 或 {@code TID:xxx;SID:yyy}。
 *
 * <p>兼容别名：{@code tid}/{@code sid}/{@code trace}/{@code span}（大小写不敏感）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"key-value", "kv"})
public class KeyValueTraceParser implements TraceParser {

    @Override
    public String name() {
        return "key-value";
    }

    @Override
    public boolean supports(String carrier) {
        return carrier != null && !parseMap(carrier).isEmpty();
    }

    @Override
    public TraceContext parse(String carrier) {
        Map<String, String> values = parseMap(carrier);
        String traceId = first(values, "traceId", "traceid", "tid", "trace");
        if (traceId == null) {
            return null;
        }
        String spanId = first(values, "spanId", "spanid", "sid", "span");
        String segmentId = first(values, "segmentId", "segmentid", "seg", "segment");
        String parent = first(values, "parentSpanId", "parentspanid", "pid");
        if (spanId == null) {
            // 只有 traceId 时视为该链路根节点
            spanId = TraceFlow.generator(null).newSpanId();
        }
        return new TraceContext(traceId, segmentId, spanId, parent, "key-value", true);
    }

    @Override
    public TraceContext parse(Map<String, String> carrier) {
        if (carrier == null || carrier.isEmpty()) {
            return null;
        }
        Map<String, String> normalized = new HashMap<>(carrier.size());
        carrier.forEach((k, v) -> {
            if (k != null && v != null) {
                normalized.put(k.toLowerCase(Locale.ROOT), v);
            }
        });
        String traceId = first(normalized, "traceid", "tid", "trace");
        if (traceId == null) {
            return null;
        }
        String spanId = first(normalized, "spanid", "sid", "span");
        return new TraceContext(traceId, first(normalized, "segmentid", "seg", "segment"),
                spanId == null ? TraceFlow.generator(null).newSpanId() : spanId,
                first(normalized, "parentspanid", "pid"), "key-value", true);
    }

    /**
     * 解析 {@code k=v} 段（; 或 , 分隔，: 也可作赋值符）。
     *
     * @param carrier 载体
     * @return 归一后的键值表（键小写）
     */
    private static Map<String, String> parseMap(String carrier) {
        Map<String, String> values = new HashMap<>(8);
        if (carrier == null) {
            return values;
        }
        for (String segment : carrier.split("[;,|]")) {
            String item = segment.trim();
            if (item.isEmpty()) {
                continue;
            }
            int eq = item.indexOf('=');
            if (eq < 0) {
                eq = item.indexOf(':');
            }
            if (eq <= 0 || eq == item.length() - 1) {
                continue;
            }
            String key = item.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String value = item.substring(eq + 1).trim();
            if (!key.isEmpty() && !value.isEmpty()) {
                values.put(key, value);
            }
        }
        return values;
    }

    /**
     * 取第一个存在的键值。
     *
     * @param values 键值表（键小写）
     * @param keys   候选键
     * @return 值或 {@code null}
     */
    private static String first(Map<String, String> values, String... keys) {
        for (String key : keys) {
            String value = values.get(key);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
