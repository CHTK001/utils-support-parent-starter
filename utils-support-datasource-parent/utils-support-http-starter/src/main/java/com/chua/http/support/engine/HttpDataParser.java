package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP 响应解析器：只解析传输层返回的原始正文为统一行模型，不发请求、不做实体映射。
 *
 * <p>信封约定：`{columns,rows,total,affectedRows,batchResults,error}`。
 * 非 2xx 或信封 `error` 非空一律抛 {@link HttpDataException} 并带状态码，禁止静默归零。</p>
 */
public final class HttpDataParser {

    private HttpDataParser() {
    }

    /**
     * 解析后的查询结果。
     *
     * @param columns 列名（有序）
     * @param rows 行数据（每行列名→值）
     * @param total 服务端报告的总数（未知为 -1）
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
        if (rowsNode != null && rowsNode.isArray()) {
            for (JsonNode rowNode : rowsNode) {
                if (rowNode != null && rowNode.isObject()) {
                    Map<String, Object> row = Wraps.linkedMap();
                    for (String col : columns) {
                        row.put(col, toPlain(rowNode.get(col)));
                    }
                    // 列定义缺失时按对象键序补齐，避免行数据被静默丢弃
                    for (Map.Entry<String, JsonNode> e : rowNode.fields().entrySet()) {
                        row.putIfAbsent(e.getKey(), toPlain(e.getValue()));
                    }
                    rows.add(Collections.unmodifiableMap(row));
                } else if (rowNode != null && rowNode.isArray()) {
                    Map<String, Object> row = Wraps.linkedMap();
                    for (int i = 0; i < columns.size() && i < rowNode.size(); i++) {
                        row.put(columns.get(i), toPlain(rowNode.get(i)));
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
        if (arr == null) {
            arr = root.get("affectedRowsList");
        }
        if (arr == null || !arr.isArray()) {
            long one = readLong(root, "affectedRows", 0L);
            return new int[]{(int) one};
        }
        int[] out = new int[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            out[i] = n == null ? 0 : (int) n.asLong(0);
        }
        return out;
    }

    private static JsonNode requireEnvelope(HttpDataTransfer.RawResponse raw) {
        Objects.requireNonNull(raw, "raw 不能为 null");
        String body = raw.body() == null ? "" : raw.body().trim();
        String errorCode = null;
        String errorMsg = null;
        JsonNode root = null;
        if (!body.isEmpty()) {
            try {
                root = Json.parse(body);
            } catch (Exception e) {
                throw new HttpDataException(raw.status(), "INVALID_JSON", "HTTP 响应不是合法 JSON: " + abbreviate(body));
            }
            if (root != null && root.isObject()) {
                JsonNode err = root.get("error");
                if (err != null && !err.isNull()) {
                    if (err.isObject()) {
                        errorCode = text(err.get("code"));
                        errorMsg = text(err.get("message"));
                        if (errorMsg == null) errorMsg = text(err.get("msg"));
                    } else {
                        errorMsg = err.asString();
                    }
                }
                if (errorMsg == null) {
                    JsonNode codeNode = root.get("code");
                    String c = text(codeNode);
                    if (c != null && root.get("success") != null && root.get("data") == null) {
                        errorCode = c;
                        errorMsg = text(root.get("msg"));
                    }
                }
            }
        }
        if (raw.status() < 200 || raw.status() >= 300) {
            String msg = errorMsg != null ? errorMsg : ("HTTP " + raw.status());
            throw new HttpDataException(raw.status(), errorCode, msg + (body.isEmpty() ? "" : " body=" + abbreviate(body)));
        }
        if (errorMsg != null) {
            throw new HttpDataException(raw.status(), errorCode, errorMsg);
        }
        if (root == null) {
            throw new HttpDataException(raw.status(), "EMPTY_RESPONSE", "HTTP 响应为空");
        }
        // ReturnResult 风格信封 {code,data:{...}}：data 即业务信封本身
        JsonNode data = root.get("data");
        if (data != null && data.isObject() && (data.has("rows") || data.has("columns") || data.has("affectedRows"))) {
            return data;
        }
        return root;
    }

    private static List<String> readColumns(JsonNode root) {
        JsonNode cols = root.get("columns");
        List<String> out = new ArrayList<>();
        if (cols != null && cols.isArray()) {
            for (JsonNode c : cols) {
                String name = text(c);
                if (name != null) {
                    out.add(name);
                }
            }
        }
        return out;
    }

    private static long readLong(JsonNode root, String field, long fallback) {
        JsonNode n = root == null ? null : root.get(field);
        if (n == null || n.isNull()) {
            return fallback;
        }
        try {
            return n.asLong(fallback);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String text(JsonNode n) {
        return n == null || n.isNull() ? null : n.asString();
    }

    private static String abbreviate(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }

    static Object toPlain(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        if (n.isObject()) {
            Map<String, Object> out = Wraps.linkedMap();
            for (Map.Entry<String, JsonNode> e : n.fields().entrySet()) {
                out.put(e.getKey(), toPlain(e.getValue()));
            }
            return out;
        }
        if (n.isArray()) {
            List<Object> out = new ArrayList<>(n.size());
            for (JsonNode item : n) {
                out.add(toPlain(item));
            }
            return out;
        }
        if (n.isNumber()) {
            // 整数优先 long，小数保留 BigDecimal 语义由上层 Converter 再归一
            String raw = n.asString();
            try {
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                    return Double.valueOf(raw);
                }
                long v = Long.parseLong(raw);
                if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) {
                    return (int) v;
                }
                return v;
            } catch (NumberFormatException e) {
                return n.asDouble();
            }
        }
        if (n.isBoolean()) {
            return n.asBoolean();
        }
        return n.asString();
    }
}
