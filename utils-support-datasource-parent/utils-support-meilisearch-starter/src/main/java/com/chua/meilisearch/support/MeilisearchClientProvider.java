package com.chua.meilisearch.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.middleware.MiddlewareCapability;
import com.chua.datasource.support.middleware.MiddlewareClientProvider;
import com.chua.datasource.support.middleware.MiddlewareConnectRequest;
import com.chua.datasource.support.middleware.MiddlewareDocument;
import com.chua.datasource.support.middleware.MiddlewareQueryResult;
import com.chua.datasource.support.middleware.MiddlewareTestResult;
import com.chua.datasource.support.middleware.MiddlewareTreeNode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Meilisearch 管理面 SPI 实现（{@link MiddlewareClientProvider}，SPI 名 {@code meilisearch}）。
 *
 * <p><b>为什么走纯 HTTP</b>：官方 Java SDK 在本仓的离线依赖仓里只有 metadata、没有 jar，
 * 引 SDK 会直接构建失败；Meilisearch 的 REST 面（{@code /health}、{@code /indexes}、
 * {@code /indexes/{uid}/search}）稳定且简单，用 JDK {@link HttpClient} 实现零额外依赖，
 * 与 {@code InfluxdbClientProvider} 同口径。</p>
 *
 * <h2>查询表达式</h2>
 * <ul>
 *   <li>{@code indexes} —— 列出索引（与左侧树一致）；</li>
 *   <li>{@code stats} —— 当前索引的文档统计；</li>
 *   <li>其它任意文本 —— 当作搜索关键词，在当前索引（{@code request.database()}）里检索。</li>
 * </ul>
 *
 * <p><b>凭据</b>：Meilisearch 用 {@code Authorization: Bearer <masterKey>}；
 * 数据源行的密码字段承载该 Key（与 InfluxDB 的 token 传法一致）。</p>
 *
 * <p><b>未实测</b>：本机没有 Meilisearch 实例，真实索引/搜索链路未联调；
 * 单元测试用本地 HTTP 桩覆盖解析与失败降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(MiddlewareClientProvider.SPI_NAME)
public class MeilisearchClientProvider implements MiddlewareClientProvider {

    /**
     * 默认 HTTP 端口
     */
    private static final int DEFAULT_PORT = 7700;

    /**
     * HTTP 超时：管理面要秒级返回
     */
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(8);

    /**
     * JDK HTTP 客户端
     */
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(HTTP_TIMEOUT)
            .build();

    /**
     * JSON 解析器
     */
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String name() {
        return "meilisearch";
    }

    @Override
    public String displayName() {
        return "Meilisearch 全文搜索";
    }

    @Override
    public int defaultPort() {
        return DEFAULT_PORT;
    }

    @Override
    public MiddlewareCapability capability() {
        return new MiddlewareCapability(
                true, true, true, true,
                "索引 (Indexes)", "文档 (Documents)",
                "输入查询：indexes / stats / 其它文本按关键词搜索当前索引",
                "只读查询支持 indexes（索引列表）、stats（当前索引统计）、"
                        + "任意关键词（在当前索引中检索）");
    }

    @Override
    public MiddlewareTestResult test(MiddlewareConnectRequest request) {
        try {
            HttpResponse<String> response = send(request, "GET", "/health", null, null);
            if (response.statusCode() >= 400) {
                return MiddlewareTestResult.fail("HTTP " + response.statusCode() + ": " + response.body());
            }
            JsonNode root = parse(response.body());
            String status = root == null ? "" : root.path("status").asText("");
            if (status.isEmpty()) {
                return MiddlewareTestResult.fail("响应缺少 status 字段");
            }
            return MiddlewareTestResult.ok(status, "Meilisearch (" + status + ")");
        } catch (Exception e) {
            return MiddlewareTestResult.fail(String.valueOf(e.getMessage()));
        }
    }

    @Override
    public List<MiddlewareTreeNode> listTopNodes(MiddlewareConnectRequest request) {
        List<MiddlewareTreeNode> nodes = new ArrayList<>();
        try {
            HttpResponse<String> response = send(request, "GET", "/indexes?limit=100", null, null);
            JsonNode root = parse(response.body());
            JsonNode results = root == null ? null : root.get("results");
            if (results == null || !results.isArray()) {
                return nodes;
            }
            for (JsonNode index : results) {
                String uid = index.path("uid").asText("");
                if (uid.isEmpty()) {
                    continue;
                }
                String primaryKey = index.path("primaryKey").asText("");
                nodes.add(new MiddlewareTreeNode(uid, uid, primaryKey, null));
            }
        } catch (Exception e) {
            return List.of();
        }
        return nodes;
    }

    @Override
    public List<MiddlewareTreeNode> listChildren(MiddlewareConnectRequest request, String parentKey) {
        List<MiddlewareTreeNode> nodes = new ArrayList<>();
        if (StringUtils.isBlank(parentKey)) {
            return nodes;
        }
        try {
            HttpResponse<String> response = send(request, "GET",
                    "/indexes/" + encode(parentKey) + "/documents?limit=50", null, null);
            JsonNode root = parse(response.body());
            JsonNode results = root == null ? null : root.get("results");
            if (results == null || !results.isArray()) {
                return nodes;
            }
            for (JsonNode doc : results) {
                String id = doc.path("id").asText("");
                if (id.isEmpty()) {
                    id = doc.toString();
                }
                nodes.add(new MiddlewareTreeNode(id, id, "", null));
            }
        } catch (Exception e) {
            return List.of();
        }
        return nodes;
    }

    @Override
    public MiddlewareQueryResult query(MiddlewareConnectRequest request, String expression, int limit) {
        if (StringUtils.isBlank(expression)) {
            return MiddlewareQueryResult.fail("查询表达式为空。支持：indexes / stats / 关键词");
        }
        String cmd = expression.trim();
        long start = System.currentTimeMillis();
        try {
            if (cmd.equalsIgnoreCase("indexes")) {
                return queryIndexes(request, limit, start);
            }
            if (cmd.equalsIgnoreCase("stats")) {
                return queryStats(request, start);
            }
            return search(request, cmd, limit, start);
        } catch (Exception e) {
            return MiddlewareQueryResult.fail(String.valueOf(e.getMessage()));
        }
    }

    @Override
    public MiddlewareDocument document(MiddlewareConnectRequest request, String scope, String key) {
        if (StringUtils.isBlank(scope) || StringUtils.isBlank(key)) {
            return null;
        }
        try {
            HttpResponse<String> response = send(request, "GET",
                    "/indexes/" + encode(scope) + "/documents/" + encode(key), null, null);
            if (response.statusCode() >= 400) {
                return null;
            }
            JsonNode doc = parse(response.body());
            if (doc == null) {
                return null;
            }
            return new MiddlewareDocument("文档 " + key, mapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(doc), Map.of());
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 索引列表查询。
     */
    private MiddlewareQueryResult queryIndexes(MiddlewareConnectRequest request, int limit, long start)
            throws Exception {
        HttpResponse<String> response = send(request, "GET",
                "/indexes?limit=" + Math.max(1, limit), null, null);
        JsonNode root = parse(response.body());
        JsonNode results = root == null ? null : root.get("results");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (results != null && results.isArray()) {
            for (JsonNode index : results) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("uid", index.path("uid").asText(""));
                row.put("primaryKey", index.path("primaryKey").asText(""));
                row.put("createdAt", index.path("createdAt").asText(""));
                row.put("updatedAt", index.path("updatedAt").asText(""));
                rows.add(row);
            }
        }
        return MiddlewareQueryResult.of(List.of("uid", "primaryKey", "createdAt", "updatedAt"),
                rows, false, rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 当前索引统计。
     */
    private MiddlewareQueryResult queryStats(MiddlewareConnectRequest request, long start) throws Exception {
        String index = request.database();
        if (StringUtils.isBlank(index)) {
            return MiddlewareQueryResult.fail("未指定索引（数据源的 database 字段）");
        }
        HttpResponse<String> response = send(request, "GET",
                "/indexes/" + encode(index) + "/stats", null, null);
        JsonNode root = parse(response.body());
        List<Map<String, Object>> rows = new ArrayList<>();
        if (root != null) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", index);
            row.put("numberOfDocuments", root.path("numberOfDocuments").asLong(0));
            row.put("isIndexing", root.path("isIndexing").asBoolean(false));
            row.put("fieldDistribution", root.path("fieldDistribution").toString());
            rows.add(row);
        }
        return MiddlewareQueryResult.of(List.of("index", "numberOfDocuments", "isIndexing", "fieldDistribution"),
                rows, false, rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 在当前索引里按关键词搜索。
     */
    private MiddlewareQueryResult search(MiddlewareConnectRequest request, String keyword, int limit, long start)
            throws Exception {
        String index = request.database();
        if (StringUtils.isBlank(index)) {
            return MiddlewareQueryResult.fail("未指定索引（数据源的 database 字段），无法搜索");
        }
        String body = mapper.writeValueAsString(Map.of(
                "q", keyword,
                "limit", Math.max(1, limit)));
        HttpResponse<String> response = send(request, "POST",
                "/indexes/" + encode(index) + "/search", body, "application/json");
        JsonNode root = parse(response.body());
        JsonNode hits = root == null ? null : root.get("hits");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (hits != null && hits.isArray()) {
            for (JsonNode hit : hits) {
                Map<String, Object> row = new LinkedHashMap<>();
                hit.fields().forEachRemaining(entry -> row.put(entry.getKey(),
                        entry.getValue().isValueNode() ? entry.getValue().asText() : entry.getValue().toString()));
                rows.add(row);
            }
        }
        long total = root == null ? rows.size() : root.path("estimatedTotalHits").asLong(rows.size());
        // 列取所有命中的键并集（Meilisearch 文档字段不固定）
        List<String> columns = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            for (String column : row.keySet()) {
                if (!columns.contains(column)) {
                    columns.add(column);
                }
            }
        }
        return MiddlewareQueryResult.of(columns, rows, false, total, System.currentTimeMillis() - start);
    }

    /**
     * 发一次 HTTP 请求（Meilisearch 用 Bearer masterKey，取自数据源密码字段）。
     */
    private HttpResponse<String> send(MiddlewareConnectRequest request, String method, String path,
                                      String body, String contentType) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl(request) + path))
                .timeout(HTTP_TIMEOUT);
        String masterKey = request.password();
        if (StringUtils.isNotBlank(masterKey)) {
            builder.header("Authorization", "Bearer " + masterKey);
        }
        if (body != null) {
            builder.header("Content-Type", contentType == null ? "application/json" : contentType);
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("HTTP " + response.statusCode() + ": " + response.body());
        }
        return response;
    }

    /**
     * 基础地址：{@code http://host:port}。
     */
    private String baseUrl(MiddlewareConnectRequest request) {
        return "http://" + request.address();
    }

    /**
     * 解析 JSON，空响应返回 null。
     */
    private JsonNode parse(String body) throws Exception {
        if (StringUtils.isBlank(body)) {
            return null;
        }
        return mapper.readTree(body);
    }

    /**
     * 路径段编码（索引 uid / 文档 id 可能含特殊字符）。
     */
    private static String encode(String segment) {
        return java.net.URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}