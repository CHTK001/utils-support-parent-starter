package com.chua.datasource.support.directory;

import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把归一化的 {@link CdcEvent} 还原成 Debezium 兼容 JSON，供 {@code PolledDirectory} 通道使用。
 *
 * <p>datapool 的目录监听通道用 {@code DebeziumCdcSupport#toEvent(String)} 解析事件，
 * 它读的是 {@code op / before / after / source.db / source.table} 这几个顶层键。非 Debezium 的实现
 * （TiDB 轮询式、MongoDB change stream）只要按同一形状输出，消费方就不必为每个数据库写第二套解析。
 * 形状：{@code {"op":"c|u|d","before":{},"after":{},"source":{"db":"","table":""},"ts_ms":0}}</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class CdcEventJson {

    /**
     * 工具类不允许实例化。
     */
    private CdcEventJson() {
    }

    /**
     * 序列化成 Debezium 兼容 JSON。
     *
     * <p>标量直出（数字、布尔原样），字节数组按 Base64，其余复杂值转字符串；不静默丢字段。</p>
     *
     * @param event 变更事件，可为 null
     * @return JSON 文本；入参为空时返回 null
     */
    public static String toDebeziumJson(CdcEvent event) {
        if (event == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"op\":\"").append(opCode(event.op())).append('"');
        sb.append(",\"before\":");
        appendMap(sb, event.before());
        sb.append(",\"after\":");
        appendMap(sb, event.after());
        sb.append(",\"source\":{\"db\":");
        appendString(sb, event.database());
        sb.append(",\"table\":");
        appendString(sb, event.table());
        sb.append("},\"ts_ms\":").append(event.timestamp()).append('}');
        return sb.toString();
    }

    /**
     * 操作归一成 Debezium 的 op 码。
     *
     * @param op 操作
     * @return c / u / d
     */
    private static String opCode(String op) {
        return switch (op == null ? "" : op) {
            case "INSERT" -> "c";
            case "UPDATE" -> "u";
            case "DELETE" -> "d";
            default -> "r";
        };
    }

    /**
     * 输出对象。
     *
     * @param sb   输出
     * @param data 行
     */
    private static void appendMap(StringBuilder sb, Map<String, Object> data) {
        sb.append('{');
        if (data != null && !data.isEmpty()) {
            boolean first = true;
            for (Map.Entry<String, Object> entry : new LinkedHashMap<>(data).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendString(sb, entry.getKey());
                sb.append(':');
                appendValue(sb, entry.getValue());
            }
        }
        sb.append('}');
    }

    /**
     * 输出值。
     *
     * @param sb    输出
     * @param value 值
     */
    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof byte[] bytes) {
            appendString(sb, Base64.getEncoder().encodeToString(bytes));
        } else if (value instanceof Map<?, ?> map) {
            StringBuilder nested = new StringBuilder();
            nested.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    nested.append(',');
                }
                first = false;
                appendString(nested, String.valueOf(entry.getKey()));
                nested.append(':');
                appendValue(nested, entry.getValue());
            }
            nested.append('}');
            sb.append(nested);
        } else {
            appendString(sb, String.valueOf(value));
        }
    }

    /**
     * 输出带转义的字符串。
     *
     * @param sb    输出
     * @param value 值
     */
    private static void appendString(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
