package com.chua.sonnetdb.support;

import com.chua.common.support.lang.json.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * 本机 SonnetDB 桩：只替换外部数据库，HTTP 链路保持真实。
 *
 * <p>按 SonnetDB Server 的公开协议实现四个入口：</p>
 * <ul>
 *   <li>{@code POST /v1/db/{db}/sql} → {@code application/x-ndjson}（meta / 行 / end）；</li>
 *   <li>{@code POST /v1/db} → 201 新建 / 200 已存在；</li>
 *   <li>{@code POST /write?db=&precision=} → 204；</li>
 *   <li>{@code GET /healthz/live} → 可配置状态码。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class FakeSonnetdb implements AutoCloseable {

    /**
     * 一次 HTTP 响应。
     *
     * @param status      状态码
     * @param contentType 内容类型
     * @param body        响应体
     */
    public record Reply(int status, String contentType, String body) {

        /**
         * 构造 200 的 NDJSON 响应。
         *
         * @param body NDJSON 文本
         * @return 响应
         */
        public static Reply ndjson(String body) {
            return new Reply(200, "application/x-ndjson; charset=utf-8", body);
        }

        /**
         * 构造 JSON 错误响应。
         *
         * @param status  状态码
         * @param code    错误标识
         * @param message 说明
         * @return 响应
         */
        public static Reply error(int status, String code, String message) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", code);
            body.put("message", message);
            return new Reply(status, "application/json; charset=utf-8", Json.toJson(body));
        }
    }

    /**
     * 服务端
     */
    private final HttpServer server;

    /**
     * SQL 请求体（原始 JSON）
     */
    private final List<String> sqlRequests = new CopyOnWriteArrayList<>();

    /**
     * 由 SQL 请求体解析出的语句
     */
    private final List<String> statements = new CopyOnWriteArrayList<>();

    /**
     * 请求路径
     */
    private final List<String> paths = new CopyOnWriteArrayList<>();

    /**
     * 鉴权头
     */
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();

    /**
     * 行协议查询串
     */
    private final List<String> writeQueries = new CopyOnWriteArrayList<>();

    /**
     * 行协议请求体
     */
    private final List<String> writeBodies = new CopyOnWriteArrayList<>();

    /**
     * 建库请求体
     */
    private final List<String> createBodies = new CopyOnWriteArrayList<>();

    /**
     * SQL 响应生成器
     */
    private volatile Function<String, Reply> sqlHandler = sql -> Reply.ndjson(affected(0));

    /**
     * 存活检查状态码
     */
    private volatile int healthStatus = 200;

    /**
     * 建库状态码
     */
    private volatile int createStatus = 201;

    /**
     * 启动桩服务。
     *
     * @throws IOException 端口绑定失败
     */
    public FakeSonnetdb() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    /**
     * 服务端地址。
     *
     * @return {@code http://127.0.0.1:<port>}
     */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 设置 SQL 响应生成器。
     *
     * @param handler 由语句生成响应
     */
    public void onSql(Function<String, Reply> handler) {
        this.sqlHandler = handler;
    }

    /**
     * 设置存活检查状态码。
     *
     * @param status 状态码
     */
    public void healthStatus(int status) {
        this.healthStatus = status;
    }

    /**
     * 设置建库状态码。
     *
     * @param status 201 新建 / 200 已存在
     */
    public void createStatus(int status) {
        this.createStatus = status;
    }

    /**
     * SQL 请求体（原始 JSON）。
     *
     * @return 请求体列表
     */
    public List<String> sqlRequests() {
        return sqlRequests;
    }

    /**
     * 由请求体解析出的 SQL 语句。
     *
     * @return 语句列表
     */
    public List<String> statements() {
        return statements;
    }

    /**
     * SQL 请求路径（用于断言数据面按库寻址）。
     *
     * @return 路径列表
     */
    public List<String> paths() {
        return paths;
    }

    /**
     * 鉴权头。
     *
     * @return 头列表
     */
    public List<String> authHeaders() {
        return authHeaders;
    }

    /**
     * 行协议查询串。
     *
     * @return 查询串列表
     */
    public List<String> writeQueries() {
        return writeQueries;
    }

    /**
     * 行协议请求体。
     *
     * @return 请求体列表
     */
    public List<String> writeBodies() {
        return writeBodies;
    }

    /**
     * 建库请求体。
     *
     * @return 请求体列表
     */
    public List<String> createBodies() {
        return createBodies;
    }

    /**
     * 构造 SELECT 的 NDJSON 响应：meta + 行 + end。
     *
     * @param columns 列名
     * @param rows    行值
     * @return NDJSON 文本
     */
    public static String select(List<String> columns, List<List<Object>> rows) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("type", "meta");
        meta.put("columns", columns);
        StringBuilder body = new StringBuilder(Json.toJson(meta)).append('\n');
        for (List<Object> row : rows) {
            body.append(Json.toJson(row)).append('\n');
        }
        body.append(Json.toJson(end(rows.size(), -1L))).append('\n');
        return body.toString();
    }

    /**
     * 构造 DML/DDL 的 NDJSON 响应：空 meta + end。
     *
     * @param recordsAffected 影响行数
     * @return NDJSON 文本
     */
    public static String affected(int recordsAffected) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("type", "meta");
        meta.put("columns", List.of());
        return Json.toJson(meta) + "\n" + Json.toJson(end(0, (long) recordsAffected)) + "\n";
    }

    /**
     * 构造 end 行。
     *
     * @param rowCount        返回行数
     * @param recordsAffected 影响行数
     * @return end 行映射
     */
    private static Map<String, Object> end(int rowCount, long recordsAffected) {
        Map<String, Object> end = new LinkedHashMap<>();
        end.put("type", "end");
        end.put("rowCount", (long) rowCount);
        end.put("recordsAffected", recordsAffected);
        end.put("elapsedMilliseconds", 1.5d);
        end.put("truncated", false);
        return end;
    }

    /**
     * 释放端口。
     */
    @Override
    public void close() {
        server.stop(0);
    }

    /**
     * 统一路由。
     *
     * @param exchange HTTP 交换
     * @throws IOException 读写失败
     */
    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                authHeaders.add(auth);
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("/healthz/live".equals(path)) {
                respond(exchange, healthStatus, "text/plain; charset=utf-8", "");
                return;
            }
            if ("/write".equals(path)) {
                writeQueries.add(String.valueOf(exchange.getRequestURI().getRawQuery()));
                writeBodies.add(body);
                respond(exchange, 204, "text/plain; charset=utf-8", "");
                return;
            }
            if ("/v1/db".equals(path)) {
                createBodies.add(body);
                String name = Json.parse(body).get("name").toStringValue("");
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("name", name);
                payload.put("status", createStatus == 201 ? "created" : "exists");
                respond(exchange, createStatus, "application/json; charset=utf-8", Json.toJson(payload));
                return;
            }
            if (path.startsWith("/v1/db/") && path.endsWith("/sql")) {
                sqlRequests.add(body);
                paths.add(path);
                String sql = Json.parse(body).get("sql").toStringValue("");
                statements.add(sql);
                Reply reply = sqlHandler.apply(sql);
                respond(exchange, reply.status(), reply.contentType(), reply.body());
                return;
            }
            respond(exchange, 404, "application/json; charset=utf-8",
                    "{\"error\":\"not_found\",\"message\":\"\"}");
        } catch (RuntimeException e) {
            respond(exchange, 500, "application/json; charset=utf-8",
                    "{\"error\":\"stub_failure\",\"message\":\"" + e.getMessage() + "\"}");
        }
    }

    /**
     * 写回响应。
     *
     * @param exchange    HTTP 交换
     * @param status      状态码
     * @param contentType 内容类型
     * @param body        响应体
     * @throws IOException 写失败
     */
    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * 生成占位行（避免测试里反复 new）。
     *
     * @param values 列值
     * @return 行
     */
    public static List<Object> row(Object... values) {
        List<Object> row = new ArrayList<>(values.length);
        for (Object value : values) {
            row.add(value);
        }
        return row;
    }
}
