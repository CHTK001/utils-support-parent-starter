package com.chua.sonnetdb.support.client;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.StringUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SonnetDB HTTP 客户端：数据面 SQL 与行协议写入的唯一底座。
 *
 * <h2>协议口径（来自 SonnetDB Server 源码与官方文档）</h2>
 * <ul>
 *   <li>SQL：{@code POST /v1/db/{db}/sql}，请求体 {@code {"sql":"..."}}，
 *       响应 {@code application/x-ndjson}：首行 {@code {"type":"meta","columns":[...]}}、
 *       中间行为 JSON 数组、末行 {@code {"type":"end","rowCount":N,"recordsAffected":M,...}}；
 *       任意位置可能出现错误行 {@code {"error":"...","message":"..."}}。</li>
 *   <li>行协议写入：{@code POST /write?db={db}&precision={p}}，成功 {@code 204}。</li>
 *   <li>建库：{@code POST /v1/db}，请求体 {@code {"name":"..."}}，{@code 201}=新建、{@code 200}=已存在。</li>
 *   <li>存活检查：{@code GET /healthz/live}。</li>
 *   <li>鉴权：{@code Authorization: Bearer <token>}；配置了用户名时改用 HTTP Basic。</li>
 * </ul>
 *
 * <p>服务端线协议只接受 SQL 字符串，不接受服务端参数绑定；参数内联由
 * {@code SonnetdbEngine} 统一转字面量，本类只负责传输、NDJSON 解析与错误映射。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SonnetdbClient implements AutoCloseable {

    /**
     * SQL 路径前缀
     */
    private static final String SQL_PATH_PREFIX = "/v1/db/";

    /**
     * 存活检查路径
     */
    private static final String HEALTH_PATH = "/healthz/live";

    /**
     * 建库路径
     */
    private static final String DATABASE_PATH = "/v1/db";

    /**
     * 行协议写入路径
     */
    private static final String WRITE_PATH = "/write";

    /**
     * 连接配置（地址已归一化）
     */
    private final SonnetdbSettings settings;

    /**
     * JDK HTTP 客户端
     */
    private final HttpClient httpClient;

    /**
     * 关闭标记
     */
    private volatile boolean closed;

    /**
     * 构造客户端。
     *
     * @param settings 连接配置
     */
    public SonnetdbClient(SonnetdbSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("SonnetDB 连接配置不能为空");
        }
        this.settings = settings;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(settings.connectTimeout())
                .build();
    }

    /**
     * 创建客户端。
     *
     * @param settings 连接配置
     * @return 客户端实例
     */
    public static SonnetdbClient of(SonnetdbSettings settings) {
        return new SonnetdbClient(settings);
    }

    /**
     * 当前连接配置。
     *
     * @return 连接配置
     */
    public SonnetdbSettings settings() {
        return settings;
    }

    /**
     * 是否已配置服务端地址。
     *
     * @return 已配置返回 true
     */
    public boolean isConfigured() {
        return settings.isConfigured();
    }

    /**
     * 服务端地址（已归一化，无末尾斜杠）。
     *
     * @return 地址
     */
    public String baseUrl() {
        return settings.url();
    }

    /**
     * 目标数据库名。
     *
     * @return 数据库名；未配置时 null
     */
    public String database() {
        return settings.database();
    }

    /**
     * 执行一条 SQL 并返回完整结果（SELECT 取列与行，DML/DDL 取影响行数）。
     *
     * @param statement SQL 语句（单条；服务端线协议不接受多语句脚本）
     * @return 执行结果
     * @throws SonnetdbException 服务端拒绝（状态码 + 错误标识）或链路失败
     */
    public SonnetdbSqlResult sql(String statement) {
        String sql = requireStatement(statement);
        String database = requireDatabase();
        URI uri = URI.create(baseUrl() + SQL_PATH_PREFIX + encode(database) + "/sql");
        String payload = Json.toJson(Map.of("sql", sql));
        HttpRequest request = newRequest(uri)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        return exchange(request);
    }

    /**
     * 执行查询并返回「列名 → 值」行列表。
     *
     * @param statement SQL 查询语句
     * @return 行列表；无结果返回空列表
     */
    public List<Map<String, Object>> query(String statement) {
        return sql(statement).asMaps();
    }

    /**
     * 执行写入语句并返回影响行数。
     *
     * <p>服务端 {@code end} 行给出 {@code recordsAffected}；DDL 与未回报语句返回 0，
     * 不伪造行数。</p>
     *
     * @param statement SQL 写入 / DDL 语句
     * @return 影响行数（{@code recordsAffected < 0} 时按 0 处理）
     */
    public int update(String statement) {
        int affected = sql(statement).recordsAffected();
        return Math.max(affected, 0);
    }

    /**
     * 存活检查：请求 {@code GET /healthz/live}。
     *
     * <p>只表示进程与 HTTP 管线有响应，不代表完成初始化或依赖就绪。</p>
     *
     * @return 2xx 返回 true；任何异常返回 false
     */
    public boolean ping() {
        if (!isConfigured()) {
            return false;
        }
        try {
            HttpRequest request = newRequest(URI.create(baseUrl() + HEALTH_PATH)).GET().build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (IOException | RuntimeException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 创建数据库。
     *
     * @param name 数据库名（服务端校验合法性）
     * @return true 表示本次新建；false 表示库已存在
     * @throws SonnetdbException 服务端拒绝（如非 admin 返回 forbidden）
     */
    public boolean createDatabase(String name) {
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("数据库名不能为空");
        }
        String payload = Json.toJson(Map.of("name", name.trim()));
        HttpRequest request = newRequest(URI.create(baseUrl() + DATABASE_PATH))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status == 201) {
                return true;
            }
            if (status == 200) {
                return false;
            }
            throw error(status, response.body());
        } catch (IOException e) {
            throw SonnetdbException.transport("SonnetDB 建库请求失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 建库请求被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 以 InfluxDB 兼容的行协议写入时序数据。
     *
     * @param lines     行协议文本（每行自带 measurement）
     * @param precision 时间戳精度：{@code n/ns/u/us/ms/s}；null 表示用服务端缺省（ns）
     */
    public void writeLineProtocol(String lines, String precision) {
        if (StringUtils.isBlank(lines)) {
            throw new IllegalArgumentException("行协议内容不能为空");
        }
        String database = requireDatabase();
        StringBuilder uri = new StringBuilder(baseUrl())
                .append(WRITE_PATH).append("?db=").append(encode(database));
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
            throw SonnetdbException.transport("SonnetDB 行协议写入失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 行协议写入被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 关闭底层 HTTP 客户端；关闭后拒绝后续请求。
     */
    @Override
    public void close() {
        closed = true;
        try {
            httpClient.close();
        } catch (RuntimeException ignored) {
            // 关闭失败无需处理：连接已废弃
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 发送 SQL 请求并按 NDJSON 解析响应。
     *
     * @param request 已构造请求
     * @return 执行结果
     */
    private SonnetdbSqlResult exchange(HttpRequest request) {
        ensureOpen();
        try {
            HttpResponse<InputStream> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    throw error(status, new String(body.readAllBytes(), StandardCharsets.UTF_8));
                }
                return parseNdjson(new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            throw SonnetdbException.transport("SonnetDB 请求失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 请求被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 解析 {@code application/x-ndjson} 结果流。
     *
     * @param reader 响应体读取器
     * @return 执行结果
     * @throws IOException 读取失败
     */
    private static SonnetdbSqlResult parseNdjson(BufferedReader reader) throws IOException {
        List<String> columns = List.of();
        boolean metaSeen = false;
        List<List<Object>> rows = new ArrayList<>();
        int recordsAffected = -1;
        long rowCount = -1;
        boolean truncated = false;
        boolean ended = false;
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.charAt(0) == '[') {
                if (!metaSeen) {
                    throw new SonnetdbException(200, "bad_frame",
                            "SonnetDB 结果行早于列元信息（meta）出现，无法确定列名");
                }
                rows.add(parseRow(trimmed, columns.size()));
                continue;
            }
            JsonNode node = Json.parse(trimmed);
            if (!node.isObject() || node.size() == 0) {
                throw new SonnetdbException(200, "bad_frame", "SonnetDB 返回了无法解析的 NDJSON 行: " + trimmed);
            }
            JsonNode error = node.get("error");
            if (!error.isMissingValue()) {
                String code = error.toStringValue("sql_error");
                throw new SonnetdbException(200, code,
                        "SonnetDB 执行错误[" + code + "]: " + node.get("message").toStringValue(""));
            }
            String type = node.get("type").toStringValue("");
            switch (type) {
                case "meta" -> {
                    columns = toStringList(node.get("columns"));
                    metaSeen = true;
                }
                case "end" -> {
                    recordsAffected = (int) node.get("recordsAffected").toLongValue(recordsAffected);
                    rowCount = node.get("rowCount").toLongValue(rows.size());
                    truncated = node.get("truncated").toBooleanValue(false);
                    ended = true;
                }
                default -> {
                    // 结果集其它辅助行（如 columnTypes / columnSchemas）按非必需字段忽略
                }
            }
        }
        if (!ended) {
            throw new SonnetdbException(200, "incomplete_result",
                    "SonnetDB 响应缺少 end 标记，结果可能被截断，不能确认完整");
        }
        if (rowCount >= 0 && rowCount != rows.size()) {
            throw new SonnetdbException(200, "incomplete_result",
                    "SonnetDB 响应行数与 end 声明不一致: 实际 " + rows.size() + "，声明 " + rowCount);
        }
        return new SonnetdbSqlResult(columns, rows, recordsAffected, rowCount, truncated);
    }

    /**
     * 解析一行 JSON 数组为行值列表。
     *
     * @param line        原始行
     * @param columnCount 期望列数
     * @return 行值
     */
    private static List<Object> parseRow(String line, int columnCount) {
        JsonNode node = Json.parse(line);
        if (!node.isArray()) {
            throw new SonnetdbException(200, "bad_frame", "SonnetDB 返回了无法解析的结果行: " + line);
        }
        if (node.size() != columnCount) {
            throw new SonnetdbException(200, "bad_frame",
                    "SonnetDB 结果行列数 (" + node.size() + ") 与 meta (" + columnCount + ") 不一致");
        }
        List<Object> values = new ArrayList<>(columnCount);
        for (int i = 0; i < columnCount; i++) {
            values.add(toJavaValue(node.get(i)));
        }
        return values;
    }

    /**
     * JSON 节点转 Java 值：缺失与 null 都归一为 null，标量取原值，对象/数组保留 Map/List。
     *
     * @param node 节点
     * @return Java 值
     */
    private static Object toJavaValue(JsonNode node) {
        if (node == null || node.isMissingValue() || node.isNull()) {
            return null;
        }
        return node.getValue();
    }

    /**
     * 列元信息转列名列表。
     *
     * @param node {@code columns} 节点
     * @return 列名列表
     */
    private static List<String> toStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>(node.size());
        for (int i = 0; i < node.size(); i++) {
            values.add(node.get(i).toStringValue(""));
        }
        return values;
    }

    /**
     * 把非 2xx 响应体映射为异常。
     *
     * @param status HTTP 状态码
     * @param body   响应体
     * @return 异常实例
     */
    private static SonnetdbException error(int status, String body) {
        JsonNode root = Json.parse(body == null ? "" : body);
        String code = root.get("error").toStringValue("");
        String message = root.get("message").toStringValue("");
        if (StringUtils.isBlank(code)) {
            code = "http_" + status;
        }
        if (StringUtils.isBlank(message)) {
            message = body == null || body.isEmpty() ? "HTTP " + status : body;
        }
        return new SonnetdbException(status, code,
                "SonnetDB 请求失败(HTTP " + status + ", " + code + "): " + message);
    }

    /**
     * 构造带超时与鉴权头的请求构建器。
     *
     * @param uri 请求地址
     * @return 请求构建器
     */
    private HttpRequest.Builder newRequest(URI uri) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(settings.requestTimeout());
        String authHeader = buildAuthHeader();
        if (authHeader != null) {
            builder.header("Authorization", authHeader);
        }
        return builder;
    }

    /**
     * 构造鉴权头：用户名非空用 Basic，否则用 Bearer，都未配置返回 null。
     *
     * @return 鉴权头值
     */
    private String buildAuthHeader() {
        if (settings.hasBasicAuth()) {
            String raw = settings.username() + ":" + (settings.password() == null ? "" : settings.password());
            return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }
        if (settings.token() != null) {
            return "Bearer " + settings.token();
        }
        return null;
    }

    /**
     * 断言客户端未关闭。
     */
    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SonnetDB 客户端已关闭");
        }
    }

    /**
     * 断言服务端地址已配置。
     *
     * @return 服务端地址
     */
    private String requireBaseUrl() {
        if (!isConfigured()) {
            throw new IllegalStateException("SonnetDB 未配置服务端地址");
        }
        return baseUrl();
    }

    /**
     * 断言数据库名已配置。
     *
     * @return 数据库名
     */
    private String requireDatabase() {
        requireBaseUrl();
        String database = settings.database();
        if (StringUtils.isBlank(database)) {
            throw new IllegalStateException("SonnetDB 未配置数据库名：请在连接地址路径或设置里指定");
        }
        return database;
    }

    /**
     * 断言语句非空。
     *
     * @param statement SQL 语句
     * @return 去空白后的语句
     */
    private static String requireStatement(String statement) {
        if (StringUtils.isBlank(statement)) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
        return statement.trim();
    }

    /**
     * URL 编码（路径段与查询参数共用；空格按 %20 而非 +）。
     *
     * @param value 原始值
     * @return 编码结果
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * 便于诊断的行映射视图（不参与协议）。
     *
     * @param result 执行结果
     * @return 行映射列表
     */
    public static List<Map<String, Object>> asMaps(SonnetdbSqlResult result) {
        if (result == null) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> maps = new ArrayList<>(result.rows().size());
        for (Map<String, Object> row : result.asMaps()) {
            maps.add(new LinkedHashMap<>(row));
        }
        return maps;
    }
}
