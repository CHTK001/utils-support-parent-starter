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
     * 二进制帧端点路径
     */
    private static final String FRAME_PATH = "/v1/frame";

    /**
     * 事务隔离级别请求头
     */
    private static final String ISOLATION_HEADER = "X-SonnetDB-Isolation-Level";

    /**
     * 数据库端点在库名之后的部分（事务与会话共用）
     */
    private static final String TRANSACTIONS_SUFFIX = "/sql/transactions";

    /**
     * 帧关联 id 生成器（取低 32 位）
     */
    private static final java.util.concurrent.atomic.AtomicLong STREAM_IDS =
            new java.util.concurrent.atomic.AtomicLong();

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
        String database = requireDatabase();
        return executeJson(URI.create(baseUrl() + SQL_PATH_PREFIX + encode(database) + "/sql"),
                requireStatement(statement));
    }

    /**
     * 经二进制帧通道执行一条写入 / DDL（{@code POST /v1/frame}，service=SQL, op=Execute）。
     *
     * <p>服务端对该 op 只接受关系表 {@code CREATE/DROP TABLE} 与无 {@code RETURNING} 的
     * {@code INSERT/UPDATE/DELETE}；只读查询请走 {@link #sql(String)}（否则服务端回
     * {@code unsupported_capability} 错误帧）。</p>
     *
     * <p>参数按 Java 类型推断（Long/Integer → Int64、Double/Float → Float64、Boolean、String、
     * byte[]、null）；时间/Decimal/向量等精确类型不支持，需要时改走 REST。</p>
     *
     * @param statement SQL 语句
     * @param params    位置参数（{@code ?}）
     * @return 影响行数（服务端回报的 {@code recordsAffected}）
     * @throws SonnetdbException 服务端错误帧或链路失败
     */
    public long executeFrame(String statement, Object... params) {
        ensureOpen();
        String database = requireDatabase();
        String sql = requireStatement(statement);
        long streamId = STREAM_IDS.incrementAndGet() & 0xFFFFFFFFL;
        byte[] payload = SonnetdbFrame.encodeExecute(streamId, database, sql, params);
        HttpRequest request = newRequest(URI.create(baseUrl() + FRAME_PATH))
                .header("Content-Type", SonnetdbFrame.CONTENT_TYPE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        try {
            HttpResponse<byte[]> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw error(status, new String(response.body(), StandardCharsets.UTF_8));
            }
            SonnetdbFrame.Result result = SonnetdbFrame.decode(response.body());
            if (result.error()) {
                throw new SonnetdbException(200, result.errorCode(),
                        "SonnetDB 帧错误[" + result.errorCode() + "]: " + result.errorMessage());
            }
            return result.recordsAffected();
        } catch (IOException e) {
            throw SonnetdbException.transport("SonnetDB 帧请求失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 帧请求被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 开启远程轻事务（缺省 {@link SonnetdbIsolation#READ_COMMITTED}）。
     *
     * @return 事务句柄
     * @throws SonnetdbException 服务端拒绝（权限、事务数达上限等）
     */
    public SonnetdbTransaction beginTransaction() {
        return beginTransaction(SonnetdbIsolation.READ_COMMITTED);
    }

    /**
     * 开启远程轻事务。
     *
     * <p>服务端 {@code Serializable} 是表级首次读的乐观提交校验（冲突回
     * {@code table_serialization_conflict}），不是 MVCC 快照。</p>
     *
     * @param isolation 隔离级别；null 按 READ_COMMITTED
     * @return 事务句柄
     * @throws SonnetdbException 服务端拒绝（权限、事务数达上限、隔离级别不支持等）
     */
    public SonnetdbTransaction beginTransaction(SonnetdbIsolation isolation) {
        ensureOpen();
        String database = requireDatabase();
        SonnetdbIsolation level = isolation == null ? SonnetdbIsolation.READ_COMMITTED : isolation;
        HttpRequest request = newRequest(URI.create(baseUrl() + SQL_PATH_PREFIX + encode(database)
                        + "/sql/transactions"))
                .header(ISOLATION_HEADER, level.wire())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw error(status, response.body());
            }
            JsonNode root = Json.parse(response.body());
            String id = root.get("id").toStringValue("");
            if (StringUtils.isBlank(id)) {
                throw new SonnetdbException(status, "bad_response",
                        "SonnetDB 事务创建响应缺少 id: " + response.body());
            }
            String acknowledged = root.get("isolationLevel").toStringValue(level.wire());
            return new SonnetdbTransaction(this, database, id, SonnetdbIsolation.from(acknowledged));
        } catch (IOException e) {
            throw SonnetdbException.transport("SonnetDB 事务创建失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 事务创建被中断: " + e.getMessage(), e);
        }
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
     * 在事务内执行一条语句（由 {@link SonnetdbTransaction} 调用）。
     *
     * @param database  数据库名
     * @param id        事务 id
     * @param statement SQL 语句
     * @return 执行结果
     */
    SonnetdbSqlResult transactionSql(String database, String id, String statement) {
        ensureOpen();
        return executeJson(transactionUri(database, id, "/sql"), requireStatement(statement));
    }

    /**
     * 提交 / 回滚事务（由 {@link SonnetdbTransaction} 调用）。
     *
     * @param database 数据库名
     * @param id       事务 id
     * @param action   {@code commit} 或 {@code rollback}
     * @return 成功的动作名
     */
    String transactionFinish(String database, String id, String action) {
        ensureOpen();
        HttpRequest request = newRequest(transactionUri(database, id, "/" + action))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw error(status, response.body());
            }
            return action;
        } catch (IOException e) {
            throw SonnetdbException.transport("SonnetDB 事务 " + action + " 失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 事务 " + action + " 被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 查询事务终态（由 {@link SonnetdbTransaction} 调用）。
     *
     * @param database 数据库名
     * @param id       事务 id
     * @return 终态名（active/commit/rollback/unknown）
     */
    String transactionState(String database, String id) {
        ensureOpen();
        HttpRequest request = newRequest(transactionUri(database, id, "")).GET().build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw error(status, response.body());
            }
            String state = Json.parse(response.body()).get("state").toStringValue("");
            return StringUtils.isBlank(state) ? "unknown" : state;
        } catch (IOException e) {
            throw SonnetdbException.transport("SonnetDB 事务状态查询失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SonnetdbException.transport("SonnetDB 事务状态查询被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 事务端点地址。
     *
     * @param database 数据库名
     * @param id       事务 id
     * @param suffix   端点后缀（{@code /sql}、{@code /commit}、{@code /rollback} 或空串）
     * @return 地址
     */
    private URI transactionUri(String database, String id, String suffix) {
        return URI.create(baseUrl() + SQL_PATH_PREFIX + encode(database)
                + TRANSACTIONS_SUFFIX + "/" + encode(id) + suffix);
    }

    /**
     * 执行一条 SQL（JSON 请求体）并按 NDJSON 解析响应。
     *
     * @param uri       端点地址
     * @param statement SQL 语句
     * @return 执行结果
     */
    private SonnetdbSqlResult executeJson(URI uri, String statement) {
        String payload = Json.toJson(Map.of("sql", statement));
        HttpRequest request = newRequest(uri)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        return exchange(request);
    }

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
}
