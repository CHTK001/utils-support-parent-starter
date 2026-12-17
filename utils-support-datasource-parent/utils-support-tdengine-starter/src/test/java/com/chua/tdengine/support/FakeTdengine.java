package com.chua.tdengine.support;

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
 * 本机 TDengine taosAdapter 桩：只替换数据库，HTTP 链路保持真实。
 *
 * <p>实现 {@code POST /rest/sql[/db]} 与 {@code POST /influxdb/v1/write}，
 * 响应按 taosAdapter 3.x 形状（{@code code/column_meta/data/rows}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class FakeTdengine implements AutoCloseable {

    /**
     * 服务端
     */
    private final HttpServer server;

    /**
     * 收到的 SQL
     */
    private final List<String> sqlStatements = new CopyOnWriteArrayList<>();

    /**
     * 鉴权头
     */
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();

    /**
     * Schemaless 查询串
     */
    private final List<String> writeQueries = new CopyOnWriteArrayList<>();

    /**
     * Schemaless 请求体
     */
    private final List<String> writeBodies = new CopyOnWriteArrayList<>();

    /**
     * SQL 响应生成器
     */
    private volatile Function<String, String> responder = sql -> success(List.of(), List.of());

    /**
     * SQL 响应状态码
     */
    private volatile int sqlStatus = 200;

    /**
     * Schemaless 响应状态码
     */
    private volatile int writeStatus = 204;

    /**
     * 启动桩。
     *
     * @throws IOException 端口绑定失败
     */
    public FakeTdengine() throws IOException {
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
     * @param handler 由 SQL 生成响应体
     */
    public void onSql(Function<String, String> handler) {
        this.responder = handler;
    }

    /**
     * 设置 SQL 响应状态码。
     *
     * @param status 状态码
     */
    public void sqlStatus(int status) {
        this.sqlStatus = status;
    }

    /**
     * 设置 Schemaless 响应状态码。
     *
     * @param status 状态码
     */
    public void writeStatus(int status) {
        this.writeStatus = status;
    }

    /**
     * 收到的 SQL。
     *
     * @return 语句列表
     */
    public List<String> sqlStatements() {
        return sqlStatements;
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
     * Schemaless 查询串。
     *
     * @return 查询串列表
     */
    public List<String> writeQueries() {
        return writeQueries;
    }

    /**
     * Schemaless 请求体。
     *
     * @return 请求体列表
     */
    public List<String> writeBodies() {
        return writeBodies;
    }

    /**
     * 构造成功响应。
     *
     * @param columns 列名（与 {@code column_meta} 对应，类型统一按 STRING 占位）
     * @param rows    数据行
     * @return JSON 文本
     */
    public static String success(List<String> columns, List<List<Object>> rows) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", 0);
        List<List<Object>> meta = new ArrayList<>();
        for (String column : columns) {
            meta.add(List.of(column, "STRING", 64));
        }
        root.put("column_meta", meta);
        root.put("data", rows);
        root.put("rows", rows.size());
        return Json.toJson(root);
    }

    /**
     * 构造写入响应（affected_rows）。
     *
     * @param affected 影响行数
     * @return JSON 文本
     */
    public static String affected(int affected) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", 0);
        root.put("column_meta", List.of(List.of("affected_rows", "INT", 4)));
        root.put("data", List.of(List.of(affected)));
        root.put("rows", 1);
        return Json.toJson(root);
    }

    /**
     * 构造 2.x 成功响应（status/head/data/rows）。
     *
     * @param columns 列名
     * @param rows    数据行
     * @return JSON 文本
     */
    public static String success2x(List<String> columns, List<List<Object>> rows) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("status", "succ");
        root.put("head", columns);
        root.put("data", rows);
        root.put("rows", rows.size());
        return Json.toJson(root);
    }

    /**
     * 构造错误响应（HTTP 200 + code/desc）。
     *
     * @param code 错误码
     * @param desc 说明
     * @return JSON 文本
     */
    public static String error(int code, String desc) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", code);
        root.put("desc", desc);
        return Json.toJson(root);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /**
     * 生成行（允许 null 单元格）。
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
            if (path.startsWith("/rest/sql")) {
                sqlStatements.add(body);
                respond(exchange, sqlStatus, responder.apply(body));
                return;
            }
            if ("/influxdb/v1/write".equals(path)) {
                writeQueries.add(String.valueOf(exchange.getRequestURI().getRawQuery()));
                writeBodies.add(body);
                if (writeStatus >= 200 && writeStatus < 300) {
                    respond(exchange, writeStatus, "");
                } else {
                    respond(exchange, writeStatus, error(writeStatus, "schemaless write rejected"));
                }
                return;
            }
            respond(exchange, 404, error(404, "not found"));
        } catch (RuntimeException e) {
            respond(exchange, 500, error(500, e.getMessage()));
        }
    }

    /**
     * 写回响应。
     *
     * @param exchange HTTP 交换
     * @param status   状态码
     * @param body     响应体
     * @throws IOException 写失败
     */
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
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
}
