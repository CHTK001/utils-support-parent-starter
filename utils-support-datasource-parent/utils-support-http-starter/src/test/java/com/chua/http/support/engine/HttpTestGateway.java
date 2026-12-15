package com.chua.http.support.engine;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 测试网关（本模块门户测试用）：用 JDK {@link HttpServer} 承接 SQL-over-HTTP 协议，
 * 后端直连 H2 内存库执行真实 SQL。不是产品服务端，只是把协议跑通供测试断言。
 *
 * <p>端点：`POST /query`、`POST /execute`、`POST /batch`、`GET /meta`；
 * 请求体 `{sql, params|batchParams, kind}`，响应信封 `{columns,rows,total,affectedRows,batchResults}`。
 * `$bytes` 标记在服务端解开为字节数组再绑定。</p>
 */
final class HttpTestGateway implements AutoCloseable {

    private final HttpServer server;
    private final Connection backend;
    private final String baseUrl;

    HttpTestGateway(String jdbcUrl) throws Exception {
        this.backend = DriverManager.getConnection(jdbcUrl, "sa", "");
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/query", ex -> handle(ex, "query"));
        this.server.createContext("/execute", ex -> handle(ex, "execute"));
        this.server.createContext("/batch", ex -> handle(ex, "batch"));
        this.server.createContext("/meta", ex -> handleMeta(ex));
        this.server.setExecutor(new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "http-test-gateway");
            t.setDaemon(true);
            return t;
        }));
        this.server.start();
        this.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String baseUrl() {
        return baseUrl;
    }

    Connection backend() {
        return backend;
    }

    private void handleMeta(HttpExchange ex) throws IOException {
        send(ex, 200, "{\"columns\":[\"name\"],\"rows\":[{\"name\":\"meta-ok\"}],\"total\":1}");
    }

    private void handle(HttpExchange ex, String action) throws IOException {
        try {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode req = Json.parse(body);
            String sql = text(req, "sql");
            if (sql == null || sql.isBlank()) {
                send(ex, 400, "{\"error\":{\"code\":\"BAD_SQL\",\"message\":\"缺少 sql\"}}");
                return;
            }
            switch (action) {
                case "query" -> doQuery(ex, sql, readParams(req.get("params")));
                case "execute" -> doExecute(ex, sql, readParams(req.get("params")));
                case "batch" -> doBatch(ex, sql, req.get("batchParams"));
                default -> send(ex, 404, "{\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"未知端点\"}}");
            }
        } catch (Exception e) {
            send(ex, 500, "{\"error\":{\"code\":\"SERVER_ERROR\",\"message\":"
                    + Json.toJson(String.valueOf(e.getMessage())) + "}}");
        }
    }

    private void doQuery(HttpExchange ex, String sql, List<Object> params) throws Exception {
        try (PreparedStatement ps = backend.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                send(ex, 200, Json.toJson(queryEnvelope(rs)));
            }
        } catch (Exception e) {
            send(ex, 500, "{\"error\":{\"code\":\"SQL_ERROR\",\"message\":"
                    + Json.toJson(String.valueOf(e.getMessage())) + "}}");
        }
    }

    private void doExecute(HttpExchange ex, String sql, List<Object> params) throws Exception {
        try (PreparedStatement ps = backend.prepareStatement(sql)) {
            bind(ps, params);
            int affected = ps.executeUpdate();
            Map<String, Object> env = new LinkedHashMap<>();
            env.put("columns", List.of());
            env.put("rows", List.of());
            env.put("total", 0);
            env.put("affectedRows", affected);
            send(ex, 200, Json.toJson(env));
        } catch (Exception e) {
            send(ex, 500, "{\"error\":{\"code\":\"SQL_ERROR\",\"message\":"
                    + Json.toJson(String.valueOf(e.getMessage())) + "}}");
        }
    }

    private void doBatch(HttpExchange ex, String sql, JsonNode batchNode) throws Exception {
        List<List<Object>> groups = new ArrayList<>();
        if (batchNode != null && !batchNode.isMissingValue() && batchNode.isArray()) {
            for (int i = 0; i < batchNode.size(); i++) {
                groups.add(readParams(batchNode.get(i)));
            }
        }
        int[] results = new int[groups.size()];
        try (PreparedStatement ps = backend.prepareStatement(sql)) {
            for (int i = 0; i < groups.size(); i++) {
                bind(ps, groups.get(i));
                results[i] = ps.executeUpdate();
            }
        } catch (Exception e) {
            send(ex, 500, "{\"error\":{\"code\":\"SQL_ERROR\",\"message\":"
                    + Json.toJson(String.valueOf(e.getMessage())) + "}}");
            return;
        }
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("columns", List.of());
        env.put("rows", List.of());
        env.put("total", 0);
        env.put("batchResults", toList(results));
        send(ex, 200, Json.toJson(env));
    }

    private Map<String, Object> queryEnvelope(ResultSet rs) throws Exception {
        ResultSetMetaData md = rs.getMetaData();
        List<String> columns = new ArrayList<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            columns.add(md.getColumnLabel(i));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                row.put(md.getColumnLabel(i), wireValue(rs.getObject(i)));
            }
            rows.add(row);
        }
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("columns", columns);
        env.put("rows", rows);
        env.put("total", rows.size());
        return env;
    }

    private Object wireValue(Object v) {
        if (v == null || v instanceof String || v instanceof Number || v instanceof Boolean) {
            return v;
        }
        if (v instanceof byte[] bytes) {
            return Map.of("$bytes", Base64.getEncoder().encodeToString(bytes));
        }
        if (v instanceof java.sql.Date || v instanceof java.sql.Timestamp || v instanceof java.time.LocalDate
                || v instanceof java.time.LocalDateTime) {
            return v.toString();
        }
        return String.valueOf(v);
    }

    private List<Object> readParams(JsonNode node) {
        List<Object> out = new ArrayList<>();
        if (node == null || node.isMissingValue() || node.isNull() || !node.isArray()) {
            return out;
        }
        for (int i = 0; i < node.size(); i++) {
            out.add(unwrap(node.get(i)));
        }
        return out;
    }

    private Object unwrap(JsonNode n) {
        if (n == null || n.isMissingValue() || n.isNull()) {
            return null;
        }
        if (n.isObject()) {
            Object raw = n.getValue();
            if (raw instanceof Map<?, ?> map && map.containsKey("$bytes")) {
                Object b64 = map.get("$bytes");
                if (b64 instanceof String s) {
                    return Base64.getDecoder().decode(s);
                }
            }
            return n.getValue();
        }
        if (n.isNumber()) {
            return n.toBigDecimal();
        }
        if (n.isBoolean()) {
            return n.toBooleanValue();
        }
        return n.toStringValue();
    }

    private void bind(PreparedStatement ps, List<Object> params) throws Exception {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode n = node.get(field);
        return n == null || n.isMissingValue() || n.isNull() ? null : n.toStringValue();
    }

    private List<Integer> toList(int[] values) {
        List<Integer> out = new ArrayList<>(values.length);
        for (int v : values) {
            out.add(v);
        }
        return out;
    }

    private void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() throws Exception {
        server.stop(0);
        backend.close();
    }

    /** 在后端直接执行 DDL 初始化（绕过 HTTP，供三引擎同表种子）。 */
    void initSchema(String ddl) throws Exception {
        try (Statement st = backend.createStatement()) {
            st.execute(ddl);
        }
    }
}
