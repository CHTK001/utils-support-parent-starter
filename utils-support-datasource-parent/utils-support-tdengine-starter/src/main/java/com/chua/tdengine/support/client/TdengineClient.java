package com.chua.tdengine.support.client;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * TDengine REST 客户端（taosAdapter）：SQL 走 {@code POST /rest/sql}，行协议写入走
 * {@code POST /influxdb/v1/write}。
 *
 * <p>不依赖 TDengine JDBC 驱动与 native 客户端，只要 taosAdapter 可达即可；鉴权统一
 * {@code Authorization: Basic base64(user:password)}。</p>
 *
 * <h2>端点</h2>
 * <ul>
 *   <li>SQL：{@code POST /rest/sql}（未配置库）或 {@code POST /rest/sql/{db}}（3.x 按库寻址）；</li>
 *   <li>Schemaless 写入：{@code POST /influxdb/v1/write?db={db}&precision={p}}，成功 204；</li>
 *   <li>响应：3.x {@code {"code":0,"column_meta":[["ts","TIMESTAMP",8],...],"data":[...]}}；
 *       2.x {@code {"status":"succ","head":[...],"data":[...],"rows":N}}；错误为
 *       {@code {"code":N,"desc":"..."}} / {@code {"status":"error",...}}。</li>
 * </ul>
 *
 * <p><b>真实链路未实测</b>：本机没有 TDengine 实例，验证依赖本地 HTTP 桩；端点与响应形状按
 * TDengine taosAdapter 公开契约实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class TdengineClient implements AutoCloseable {

    /**
     * REST 默认端口
     */
    public static final int DEFAULT_REST_PORT = 6041;

    /**
     * SQL 路径
     */
    private static final String SQL_PATH = "/rest/sql";

    /**
     * Schemaless 写入路径
     */
    private static final String WRITE_PATH = "/influxdb/v1/write";

    /**
     * 基础地址（已归一化）
     */
    private final String baseUrl;

    /**
     * 目标数据库
     */
    private final String database;

    /**
     * 鉴权头
     */
    private final String authHeader;

    /**
     * HTTP 客户端
     */
    private final HttpClient httpClient;

    /**
     * 关闭标记
     */
    private volatile boolean closed;

    /**
     * 构造客户端。
     *
     * @param url      服务端地址，如 {@code http://127.0.0.1:6041}；未写协议补 http，未写端口补 6041
     * @param database 数据库名，可空（空则请求不带库路径）
     * @param username 用户名
     * @param password 密码
     */
    public TdengineClient(String url, String database, String username, String password) {
        this.baseUrl = normalizeUrl(url);
        this.database = StringUtils.isBlank(database) ? null : database.trim();
        this.authHeader = buildAuthHeader(username, password);
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /**
     * 创建客户端。
     *
     * @param url      服务端地址
     * @param database 数据库名
     * @param username 用户名
     * @param password 密码
     * @return 客户端
     */
    public static TdengineClient of(String url, String database, String username, String password) {
        return new TdengineClient(url, database, username, password);
    }

    /**
     * 是否已配置服务端地址。
     *
     * @return 已配置返回 true
     */
    public boolean isConfigured() {
        return baseUrl != null;
    }

    /**
     * 服务端地址。
     *
     * @return 归一化地址
     */
    public String baseUrl() {
        return baseUrl;
    }

    /**
     * 目标数据库。
     *
     * @return 数据库名；未配置为 null
     */
    public String database() {
        return database;
    }

    /**
     * 执行一条 SQL。
     *
     * @param statement SQL 语句
     * @return 执行结果
     * @throws TdengineException 服务端拒绝或链路失败
     */
    public TdengineResult sql(String statement) {
        ensureOpen();
        String sql = requireStatement(statement);
        String path = database == null ? SQL_PATH : SQL_PATH + "/" + encode(database);
        HttpRequest request = newRequest(URI.create(baseUrl + path))
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8))
                .build();
        return send(request);
    }

    /**
     * 执行查询并返回「列名 → 值」行列表。
     *
     * @param statement SQL 查询
     * @return 行列表
     */
    public List<Map<String, Object>> query(String statement) {
        return sql(statement).asMaps();
    }

    /**
     * 执行写入 / DDL 并返回影响行数。
     *
     * @param statement SQL 语句
     * @return 影响行数；DDL 与未回报为 0
     */
    public int update(String statement) {
        return sql(statement).rowsAffected();
    }

    /**
     * 以 InfluxDB 行协议（Schemaless）写入。
     *
     * @param lines     行协议文本，每行自带 measurement
     * @param precision 时间戳精度：{@code ms}/{@code us}/{@code ns}；null 用服务端缺省
     */
    public void writeLineProtocol(String lines, String precision) {
        ensureOpen();
        if (StringUtils.isBlank(lines)) {
            throw new IllegalArgumentException("行协议内容不能为空");
        }
        String db = database;
        if (StringUtils.isBlank(db)) {
            throw new IllegalStateException("TDengine 未配置数据库名，无法走 Schemaless 写入");
        }
        StringBuilder uri = new StringBuilder(baseUrl).append(WRITE_PATH)
                .append("?db=").append(encode(db));
        if (StringUtils.isNotBlank(precision)) {
            uri.append("&precision=").append(encode(precision.trim()));
        }
        HttpRequest request = newRequest(URI.create(uri.toString()))
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(lines, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return;
            }
            throw error(status, response.body());
        } catch (IOException e) {
            throw TdengineException.transport("TDengine Schemaless 写入失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw TdengineException.transport("TDengine Schemaless 写入被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 存活检查：执行 {@code SELECT 1}。
     *
     * @return 成功返回 true；任何异常返回 false
     */
    public boolean ping() {
        if (!isConfigured()) {
            return false;
        }
        try {
            sql("SELECT 1");
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 关闭客户端；关闭后拒绝后续请求。
     */
    @Override
    public void close() {
        closed = true;
        try {
            httpClient.close();
        } catch (RuntimeException ignored) {
            // 连接已废弃
        }
    }

    // ==================== 内部 ====================

    /**
     * 发送 SQL 并解析 TDengine REST 响应。
     *
     * @param request 请求
     * @return 结果
     */
    private TdengineResult send(HttpRequest request) {
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw error(status, response.body());
            }
            return parse(response.body());
        } catch (IOException e) {
            throw TdengineException.transport("TDengine 请求失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw TdengineException.transport("TDengine 请求被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 解析成功响应。
     *
     * @param body 响应体
     * @return 结果
     */
    private static TdengineResult parse(String body) {
        JsonNode root = Json.parse(body);
        if (!root.isObject() || root.size() == 0) {
            throw new TdengineException(200, -1, "TDengine 返回了无法解析的响应: " + body);
        }
        JsonNode code = root.get("code");
        String state = root.get("status").toStringValue("");
        if ("error".equalsIgnoreCase(state) || (!code.isMissingValue() && code.toIntValue(0) != 0)) {
            throw error(200, body);
        }
        List<String> columns = new ArrayList<>();
        JsonNode meta = root.get("column_meta");
        if (meta.isArray() && meta.size() > 0) {
            for (int i = 0; i < meta.size(); i++) {
                columns.add(meta.get(i).get(0).toStringValue(""));
            }
        } else {
            JsonNode head = root.get("head");
            if (head.isArray()) {
                for (int i = 0; i < head.size(); i++) {
                    columns.add(head.get(i).toStringValue(""));
                }
            }
        }
        List<List<Object>> rows = new ArrayList<>();
        JsonNode data = root.get("data");
        if (data.isArray()) {
            for (int i = 0; i < data.size(); i++) {
                JsonNode line = data.get(i);
                List<Object> row = new ArrayList<>(line.size());
                for (int j = 0; j < line.size(); j++) {
                    JsonNode cell = line.get(j);
                    row.add(cell == null || cell.isMissingValue() || cell.isNull() ? null : cell.getValue());
                }
                rows.add(row);
            }
        }
        int affected = 0;
        for (int i = 0; i < columns.size(); i++) {
            if ("affected_rows".equalsIgnoreCase(columns.get(i)) && !rows.isEmpty() && !rows.get(0).isEmpty()) {
                Object value = rows.get(0).get(0);
                affected = value instanceof Number number ? number.intValue() : 0;
            }
        }
        if (affected == 0 && columns.isEmpty()) {
            // 无列（DDL/写入未回报）时 rows 字段表示影响行数
            JsonNode count = root.get("rows");
            affected = count.toIntValue(0);
        }
        return new TdengineResult(columns, rows, affected);
    }

    /**
     * 构造错误异常。
     *
     * @param status HTTP 状态码
     * @param body   响应体
     * @return 异常
     */
    private static TdengineException error(int status, String body) {
        JsonNode root = Json.parse(body == null ? "" : body);
        int code = root.get("code").toIntValue(-1);
        String desc = root.get("desc").toStringValue("");
        if (StringUtils.isBlank(desc)) {
            desc = StringUtils.isBlank(body) ? "HTTP " + status : body;
        }
        return new TdengineException(status, code,
                "TDengine 请求失败(HTTP " + status + ", code " + code + "): " + desc);
    }

    /**
     * 构造带超时与鉴权头的请求。
     *
     * @param uri 地址
     * @return 构建器
     */
    private HttpRequest.Builder newRequest(URI uri) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30));
        if (authHeader != null) {
            builder.header("Authorization", authHeader);
        }
        return builder;
    }

    /**
     * 构造 Basic 鉴权头。
     *
     * @param username 用户名
     * @param password 密码
     * @return 头值；用户名为空返回 null
     */
    private static String buildAuthHeader(String username, String password) {
        if (StringUtils.isBlank(username)) {
            return null;
        }
        String raw = username + ":" + (password == null ? "" : password);
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 归一化地址：补协议、补默认端口、去尾斜杠。
     *
     * @param raw 原始地址
     * @return 归一化地址；空白返回 null
     */
    public static String normalizeUrl(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String normalized = raw.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "http://" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        try {
            URI uri = URI.create(normalized);
            if (uri.getPort() < 0) {
                String authority = uri.getRawAuthority();
                if (authority != null && !authority.isEmpty()) {
                    normalized = uri.getScheme() + "://" + authority + ":" + DEFAULT_REST_PORT
                            + (uri.getRawPath() == null ? "" : uri.getRawPath());
                }
            }
        } catch (RuntimeException ignored) {
            // 非法地址保持原样，由请求阶段报错
        }
        return normalized;
    }

    /**
     * 断言语句非空。
     *
     * @param statement SQL
     * @return 去空白语句
     */
    private static String requireStatement(String statement) {
        if (StringUtils.isBlank(statement)) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
        return statement.trim();
    }

    /**
     * 断言客户端未关闭。
     */
    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("TDengine 客户端已关闭");
        }
    }

    /**
     * URL 编码（空格按 %20）。
     *
     * @param value 原值
     * @return 编码结果
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
