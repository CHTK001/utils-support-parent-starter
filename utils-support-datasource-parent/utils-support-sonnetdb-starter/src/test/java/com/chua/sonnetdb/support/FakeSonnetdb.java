package com.chua.sonnetdb.support;

import com.chua.common.support.lang.json.Json;
import com.chua.sonnetdb.support.client.SonnetdbFrame;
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
     * 解析后的 SQL Execute 请求帧。
     *
     * @param streamId 关联 id
     * @param database 数据库名
     * @param sql      SQL 文本
     */
    public record FrameCall(long streamId, String database, String sql) {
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
     * 帧请求（解析后的 streamId / 库 / SQL）
     */
    private final List<FrameCall> frameCalls = new CopyOnWriteArrayList<>();

    /**
     * 事务端点请求（{@code METHOD path}）
     */
    private final List<String> transactionRequests = new CopyOnWriteArrayList<>();

    /**
     * 事务内语句
     */
    private final List<String> transactionStatements = new CopyOnWriteArrayList<>();

    /**
     * 事务创建时收到的隔离级别头
     */
    private final List<String> isolationHeaders = new CopyOnWriteArrayList<>();

    /**
     * 帧响应生成器
     */
    private volatile java.util.function.Function<FrameCall, byte[]> frameHandler =
            call -> SonnetdbFrame.encodeResponse(call.streamId(), 1);

    /**
     * 事务语句回报的影响行数
     */
    private volatile int transactionAffected = 1;

    /**
     * 事务服务端终态
     */
    private volatile String transactionState = "active";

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
     * 设置帧响应生成器。
     *
     * @param handler 由请求帧生成响应帧
     */
    public void onFrame(java.util.function.Function<FrameCall, byte[]> handler) {
        this.frameHandler = handler;
    }

    /**
     * 收到的帧请求。
     *
     * @return 请求列表
     */
    public List<FrameCall> frameCalls() {
        return frameCalls;
    }

    /**
     * 事务端点请求（{@code METHOD path}）。
     *
     * @return 请求列表
     */
    public List<String> transactionRequests() {
        return transactionRequests;
    }

    /**
     * 事务内语句。
     *
     * @return 语句列表
     */
    public List<String> transactionStatements() {
        return transactionStatements;
    }

    /**
     * 事务创建时收到的隔离级别头。
     *
     * @return 头值列表
     */
    public List<String> isolationHeaders() {
        return isolationHeaders;
    }

    /**
     * 设置事务语句回报的影响行数。
     *
     * @param affected 影响行数
     */
    public void transactionAffected(int affected) {
        this.transactionAffected = affected;
    }

    /**
     * 设置事务服务端终态（status 端点返回值）。
     *
     * @param state active/commit/rollback/unknown
     */
    public void transactionState(String state) {
        this.transactionState = state;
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
            byte[] rawBody = exchange.getRequestBody().readAllBytes();
            String body = new String(rawBody, StandardCharsets.UTF_8);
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
            if ("/v1/frame".equals(path)) {
                FrameCall call = parseFrame(rawBody);
                frameCalls.add(call);
                respondBytes(exchange, 200, SonnetdbFrame.CONTENT_TYPE, frameHandler.apply(call));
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
            if (path.contains("/sql/transactions")) {
                handleTransaction(exchange, path, body);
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
     * 写回二进制响应。
     *
     * @param exchange    HTTP 交换
     * @param status      状态码
     * @param contentType 内容类型
     * @param bytes       响应体
     * @throws IOException 写失败
     */
    private static void respondBytes(HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * 处理事务端点：创建 / 语句 / commit / rollback / status。
     *
     * @param exchange HTTP 交换
     * @param path     路径
     * @param body     请求体
     * @throws IOException 写失败
     */
    private void handleTransaction(HttpExchange exchange, String path, String body) throws IOException {
        String method = exchange.getRequestMethod();
        transactionRequests.add(method + " " + path);
        String isolation = exchange.getRequestHeaders().getFirst("X-SonnetDB-Isolation-Level");
        if (isolation != null) {
            isolationHeaders.add(isolation);
        }
        if (path.endsWith("/sql")) {
            String sql = Json.parse(body).get("sql").toStringValue("");
            transactionStatements.add(sql);
            respond(exchange, 200, "application/x-ndjson; charset=utf-8", affected(transactionAffected));
            return;
        }
        if (path.endsWith("/commit") || path.endsWith("/rollback")) {
            transactionState = path.endsWith("/commit") ? "commit" : "rollback";
            respond(exchange, 204, "text/plain; charset=utf-8", "");
            return;
        }
        if ("GET".equalsIgnoreCase(method)) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("state", transactionState);
            respond(exchange, 200, "application/json; charset=utf-8", Json.toJson(payload));
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", "tx-0001");
        payload.put("isolationLevel", isolation == null ? "read_committed" : isolation);
        respond(exchange, 200, "application/json; charset=utf-8", Json.toJson(payload));
    }

    /**
     * 解析 SQL Execute 请求帧（只取 streamId / database / sql，参数不解析）。
     *
     * @param frame 完整帧
     * @return 解析结果
     */
    private static FrameCall parseFrame(byte[] frame) {
        long streamId = (frame[8] & 0xffL)
                | ((frame[9] & 0xffL) << 8)
                | ((frame[10] & 0xffL) << 16)
                | ((frame[11] & 0xffL) << 24);
        int position = 13;
        int databaseLength = readVarUInt(frame, position);
        position = skipVarUInt(frame, position);
        String database = new String(frame, position, databaseLength, StandardCharsets.UTF_8);
        position += databaseLength;
        int sqlLength = readVarUInt(frame, position);
        position = skipVarUInt(frame, position);
        String sql = new String(frame, position, sqlLength, StandardCharsets.UTF_8);
        return new FrameCall(streamId, database, sql);
    }

    /**
     * 读 LEB128 varuint。
     *
     * @param bytes  字节
     * @param offset 偏移
     * @return 值
     */
    private static int readVarUInt(byte[] bytes, int offset) {
        int result = 0;
        int shift = 0;
        int position = offset;
        while (true) {
            int next = bytes[position++] & 0xff;
            result |= (next & 0x7f) << shift;
            if ((next & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
    }

    /**
     * 跳过 LEB128 varuint。
     *
     * @param bytes  字节
     * @param offset 偏移
     * @return 跳过后的偏移
     */
    private static int skipVarUInt(byte[] bytes, int offset) {
        int position = offset;
        while ((bytes[position++] & 0x80) != 0) {
            // 继续读
        }
        return position;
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
