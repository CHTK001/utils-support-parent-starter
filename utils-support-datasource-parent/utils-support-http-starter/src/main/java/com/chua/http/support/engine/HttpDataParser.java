package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP 响应解析器：只解析传输层返回的原始正文为统一行模型，不发请求、不做实体映射。
 *
 * <p>信封约定：`{columns,rows,total,affectedRows,batchResults,error}`。
 * 非 2xx 或信封 `error` 非空一律抛 {@link HttpDataException} 并带状态码，禁止静默归零。</p>
 *
 * <p>节点 API 以本仓 {@link JsonNode} 为准：`get(key)/get(index)` 取子节点，
 * `getValue()` 取原始值，`toJsonObject()/toJsonArray()` 取容器，
 * 数值走 `toLongValue/toDoubleValue`，文本走 `toStringValue`。</p>
 */
public final class HttpDataParser {

    private HttpDataParser() {
    }

    /**
     * 解析后的查询结果。
     *
     * @param columns 列名（有序）
     * @param rows 行数据（每行列名→值）
     * @param total 服务端报告的总数（未知为行数）
     */
    public record ParsedResult(List<String> columns, List<Map<String, Object>> rows, long total) {
        public ParsedResult {
            columns = columns == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(columns));
            rows = rows == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(rows));
        }
    }

    /**
     * HTTP 数据异常：状态码、错误码与原始正文一并保留，供门户层定位。
     */
    public static class HttpDataException extends RuntimeException {
        private final int status;
        private final String code;

        public HttpDataException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    /**
     * 解析查询响应。
     *
     * @param raw 传输层原始响应
     * @return 解析结果
     */
    public static ParsedResult parseQuery(HttpDataTransfer.RawResponse raw) {
        JsonNode root = requireEnvelope(raw);
        List<String> columns = readColumns(root);
        List<Map<String, Object>> rows = new ArrayList<>();
        JsonNode rowsNode = root.get("rows");
        if (rowsNode != null && !rowsNode.isMissingValue() && rowsNode.isArray()) {
            for (int i = 0; i < rowsNode.size(); i++) {
                JsonNode rowNode = rowsNode.get(i);
                if (rowNode == null || rowNode.isMissingValue()) {
                    continue;
                }
                if (rowNode.isObject()) {
                    Map<String, Object> row = Wraps.linkedMap();
                    for (String col : columns) {
                        row.put(col, toPlain(rowNode.get(col)));
                    }
                    // 列定义缺失时按对象键序补齐，避免行数据被静默丢弃
                    Object rawMap = rowNode.getValue();
                    if (rawMap instanceof Map<?, ?> map) {
                        for (Map.Entry<?, ?> e : map.entrySet()) {
                            String key = String.valueOf(e.getKey());
                            row.putIfAbsent(key, toPlain(e.getValue()));
                        }
                    }
                    rows.add(Collections.unmodifiableMap(row));
                } else if (rowNode.isArray()) {
                    Map<String, Object> row = Wraps.linkedMap();
                    for (int j = 0; j < columns.size() && j < rowNode.size(); j++) {
                        row.put(columns.get(j), toPlain(rowNode.get(j)));
                    }
                    rows.add(Collections.unmodifiableMap(row));
                }
            }
        }
        long total = readLong(root, "total", rows.size());
        return new ParsedResult(columns, rows, total);
    }

    /**
     * 解析更新响应，返回受影响行数。
     */
    public static int parseAffected(HttpDataTransfer.RawResponse raw) {
        JsonNode root = requireEnvelope(raw);
        return (int) readLong(root, "affectedRows", 0L);
    }

    /**
     * 解析批量响应，返回每组受影响行数。
     */
    public static int[] parseBatch(HttpDataTransfer.RawResponse raw) {
        JsonNode root = requireEnvelope(raw);
        JsonNode arr = root.get("batchResults");
        if (arr == null || arr.isMissingValue()) {
            arr = root.get("affectedRowsList");
        }
        if (arr == null || arr.isMissingValue() || !arr.isArray()) {
            long one = readLong(root, "affectedRows", 0L);
            return new int[]{(int) one};
        }
        int[] out = new int[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            out[i] = n == null || n.isMissingValue() ? 0 : (int) n.toLongValue(0L);
        }
        return out;
    }

    private static JsonNode requireEnvelope(HttpDataTransfer.RawResponse raw) {
        Objects.requireNonNull(raw, "raw 不能为 null");
        String body = raw.body() == null ? "" : raw.body().trim();
        // 信封必须是 JSON 对象：宽松 JSON 解析会把 HTML 错误页 / 裸字符串当成文本节点，
        // 若不先拦住，网关地址配错时会静默变成「0 行结果」。
        if (!body.isEmpty() && body.charAt(0) != '{') {
            throw new HttpDataException(raw.status(), "INVALID_JSON", "HTTP 响应不是合法 JSON 对象: " + abbreviate(body));
        }
        String errorCode = null;
        String errorMsg = null;
        JsonNode root = null;
        if (!body.isEmpty()) {
            try {
                root = Json.parse(body);
            } catch (Exception e) {
                throw new HttpDataException(raw.status(), "INVALID_JSON", "HTTP 响应不是合法 JSON: " + abbreviate(body));
            }
            if (root != null && !root.isMissingValue() && root.isObject()) {
                JsonNode err = root.get("error");
                if (err != null && !err.isMissingValue() && !err.isNull()) {
                    if (err.isObject()) {
                        errorCode = text(err.get("code"));
                        errorMsg = text(err.get("message"));
                        if (errorMsg == null) {
                            errorMsg = text(err.get("msg"));
                        }
                    } else {
                        errorMsg = text(err);
                    }
                }
                if (errorMsg == null) {
                    JsonNode codeNode = root.get("code");
                    String c = text(codeNode);
                    JsonNode successNode = root.get("success");
                    JsonNode dataNode = root.get("data");
                    if (c != null && successNode != null && !successNode.isMissingValue()
                            && (dataNode == null || dataNode.isMissingValue())) {
                        errorCode = c;
                        errorMsg = text(root.get("msg"));
                    }
                }
            }
        }
        if (raw.status() < 200 || raw.status() >= 300) {
            String msg = errorMsg != null ? errorMsg : ("HTTP " + raw.status());
            throw new HttpDataException(raw.status(), errorCode,
                    msg + (body.isEmpty() ? "" : " body=" + abbreviate(body)));
        }
        if (errorMsg != null) {
            throw new HttpDataException(raw.status(), errorCode, errorMsg);
        }
        if (root == null || root.isMissingValue()) {
            throw new HttpDataException(raw.status(), "EMPTY_RESPONSE", "HTTP 响应为空");
        }
        // 信封必须是 JSON 对象。宽松 JSON 解析会把 HTML 错误页/裸字符串当成文本节点返回，
        // 若不拦住，网关配错地址时会静默变成「0 行结果」，掩盖真实故障。
        if (!root.isObject()) {
            throw new HttpDataException(raw.status(), "INVALID_ENVELOPE",
                    "HTTP 响应不是对象信封: " + abbreviate(body));
        }
        // ReturnResult 风格信封 {code,data:{...}}：data 即业务信封本身
        JsonNode data = root.get("data");
        if (data != null && !data.isMissingValue() && data.isObject()
                && (!data.get("rows").isMissingValue()
                || !data.get("columns").isMissingValue()
                || !data.get("affectedRows").isMissingValue())) {
            return data;
        }
        return root;
    }

    private static List<String> readColumns(JsonNode root) {
        JsonNode cols = root.get("columns");
        List<String> out = new ArrayList<>();
        if (cols != null && !cols.isMissingValue() && cols.isArray()) {
            for (int i = 0; i < cols.size(); i++) {
                String name = text(cols.get(i));
                if (name != null) {
                    out.add(name);
                }
            }
        }
        return out;
    }

    private static long readLong(JsonNode root, String field, long fallback) {
        JsonNode n = root == null ? null : root.get(field);
        if (n == null || n.isMissingValue() || n.isNull()) {
            return fallback;
        }
        try {
            return n.toLongValue(fallback);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String text(JsonNode n) {
        if (n == null || n.isMissingValue() || n.isNull()) {
            return null;
        }
        return n.toStringValue();
    }

    private static String abbreviate(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }

    @SuppressWarnings("unchecked")
    static Object toPlain(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JsonNode node) {
            return toPlain(node);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = Wraps.linkedMap();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), toPlain(e.getValue()));
            }
            return out;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> out = new ArrayList<>();
            for (Object item : iterable) {
                out.add(toPlain(item));
            }
            return out;
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof String) {
            return value;
        }
        return String.valueOf(value);
    }

    static Object toPlain(JsonNode n) {
        if (n == null || n.isMissingValue() || n.isNull()) {
            return null;
        }
        if (n.isObject()) {
            Map<String, Object> out = Wraps.linkedMap();
            Object raw = n.getValue();
            if (raw instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    out.put(String.valueOf(e.getKey()), toPlain(e.getValue()));
                }
            }
            return out;
        }
        if (n.isArray()) {
            List<Object> out = new ArrayList<>(n.size());
            for (int i = 0; i < n.size(); i++) {
                out.add(toPlain(n.get(i)));
            }
            return out;
        }
        if (n.isNumber()) {
            String raw = n.toStringValue();
            try {
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                    return Double.valueOf(raw);
                }
                long v = Long.parseLong(raw);
                if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) {
                    return (int) v;
                }
                return v;
            } catch (Exception e) {
                return n.toDoubleValue();
            }
        }
        if (n.isBoolean()) {
            return n.toBooleanValue();
        }
        return n.toStringValue();
    }
}
