package com.chua.opensearch.support;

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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenSearch 管理面 SPI 实现（{@link MiddlewareClientProvider}，SPI 名 {@code opensearch}）。
 *
 * <p><b>与 Elasticsearch 模块的关系</b>：本仓已有 `utils-support-elasticsearch-starter`
 * （带 `elasticsearch-java` 客户端）；OpenSearch 在离线依赖仓里没有官方客户端，
 * 且其 REST 面与 Elasticsearch 7.10 兼容，因此这里用 JDK {@link HttpClient}
 * 直接打 REST，零额外依赖。</p>
 *
 * <h2>查询表达式</h2>
 * <ul>
 *   <li>{@code indices} —— 列出索引（`_cat/indices?format=json`）；</li>
 *   <li>{@code health} —— 集群健康；</li>
 *   <li>其它任意文本 —— 在当前索引（{@code request.database()}）做 `query_string` 搜索。</li>
 * </ul>
 *
 * <p><b>凭据</b>：用户名/密码走 HTTP Basic；无账号密码时按无鉴权实例处理。</p>
 *
 * <p><b>未实测</b>：本机没有 OpenSearch 实例，真实索引/搜索链路未联调；
 * 单元测试用本地 HTTP 桩覆盖解析与失败降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(MiddlewareClientProvider.SPI_NAME)
public class OpensearchClientProvider implements MiddlewareClientProvider {

    /**
     * 默认 HTTP 端口
     */
    private static final int DEFAULT_PORT = 9200;

    /**
     * HTTP 超时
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
        return "opensearch";
    }

    @Override
    public String displayName() {
        return "OpenSearch 搜索引擎";
    }

    @Override
    public int defaultPort() {
        return DEFAULT_PORT;
    }

    @Override
    public MiddlewareCapability capability() {
        return new MiddlewareCapability(
                true, true, true, true,
                "索引 (Indices)", "文档 (Documents)",
                "输入查询：indices / health / 其它文本按 query_string 搜索当前索引",
                "只读查询支持 indices（索引列表）、health（集群健康）、"
                        + "任意关键词（在当前索引中检索）");
    }

    @Override
    public MiddlewareTestResult test(MiddlewareConnectRequest request) {
        try {
            HttpResponse<String> response = send(request, "GET", "/_cluster/health", null, null);
            JsonNode root = parse(response.body());
            String status = root == null ? "" : root.path("status").asText("");
            if (status.isEmpty()) {
                return MiddlewareTestResult.fail("响应缺少 status 字段");
            }
            String clusterName = root.path("cluster_name").asText("");
            return MiddlewareTestResult.ok(status, "OpenSearch (" + clusterName + ")");
        } catch (Exception e) {
            return MiddlewareTestResult.fail(String.valueOf(e.getMessage()));
        }
    }

    @Override
    public List<MiddlewareTreeNode> listTopNodes(MiddlewareConnectRequest request) {
        List<MiddlewareTreeNode> nodes = new ArrayList<>();
        try {
            HttpResponse<String> response = send(request, "GET", "/_cat/indices?format=json", null, null);
            JsonNode results = parse(response.body());
            if (results == null || !results.isArray()) {
                return nodes;
            }
            for (JsonNode index : results) {
                String name = index.path("index").asText("");
                if (name.isEmpty()) {
                    continue;
                }
                long docs = parseLong(index.path("docs.count").asText("0"));
                nodes.add(new MiddlewareTreeNode(name, name, index.path("status").asText(""), docs));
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
                    "/" + encode(parentKey) + "/_search?size=50", null, null);
            JsonNode hits = hitsOf(response.body());
            if (hits == null) {
                return nodes;
            }
            for (JsonNode hit : hits) {
                String id = hit.path("_id").asText("");
                if (!id.isEmpty()) {
                    nodes.add(new MiddlewareTreeNode(id, id, hit.path("_index").asText(""), null));
                }
            }
        } catch (Exception e) {
            return List.of();
        }
        return nodes;
    }

    @Override
    public MiddlewareQueryResult query(MiddlewareConnectRequest request, String expression, int limit) {
        if (StringUtils.isBlank(expression)) {
            return MiddlewareQueryResult.fail("查询表达式为空。支持：indices / health / 关键词");
        }
        String cmd = expression.trim();
        long start = System.currentTimeMillis();
        try {
            if (cmd.equalsIgnoreCase("indices")) {
                return queryIndices(request, limit, start);
            }
            if (cmd.equalsIgnoreCase("health")) {
                return queryHealth(request, start);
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
                    "/" + encode(scope) + "/_doc/" + encode(key), null, null);
            JsonNode root = parse(response.body());
            if (root == null) {
                return null;
            }
            JsonNode source = root.has("_source") ? root.get("_source") : root;
            return new MiddlewareDocument("文档 " + key,
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(source),
                    Map.of("index", scope, "id", key));
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 索引列表。
     */
    private MiddlewareQueryResult queryIndices(MiddlewareConnectRequest request, int limit, long start)
            throws Exception {
        HttpResponse<String> response = send(request, "GET", "/_cat/indices?format=json", null, null);
        JsonNode results = parse(response.body());
        List<Map<String, Object>> rows = new ArrayList<>();
        if (results != null && results.isArray()) {
            int max = Math.max(1, limit);
            for (JsonNode index : results) {
                if (rows.size() >= max) {
                    break;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", index.path("index").asText(""));
                row.put("status", index.path("status").asText(""));
                row.put("health", index.path("health").asText(""));
                row.put("docs.count", index.path("docs.count").asText(""));
                row.put("store.size", index.path("store.size").asText(""));
                rows.add(row);
            }
        }
        return MiddlewareQueryResult.of(List.of("index", "status", "health", "docs.count", "store.size"),
                rows, false, rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 集群健康。
     */
    private MiddlewareQueryResult queryHealth(MiddlewareConnectRequest request, long start) throws Exception {
        HttpResponse<String> response = send(request, "GET", "/_cluster/health", null, null);
        JsonNode root = parse(response.body());
        List<Map<String, Object>> rows = new ArrayList<>();
        if (root != null) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cluster_name", root.path("cluster_name").asText(""));
            row.put("status", root.path("status").asText(""));
            row.put("number_of_nodes", root.path("number_of_nodes").asInt(0));
            row.put("active_shards", root.path("active_shards").asInt(0));
            rows.add(row);
        }
        return MiddlewareQueryResult.of(List.of("cluster_name", "status", "number_of_nodes", "active_shards"),
                rows, false, rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 在当前索引里按 query_string 搜索。
     */
    private MiddlewareQueryResult search(MiddlewareConnectRequest request, String keyword, int limit, long start)
            throws Exception {
        String index = request.database();
        if (StringUtils.isBlank(index)) {
            return MiddlewareQueryResult.fail("未指定索引（数据源的 database 字段），无法搜索");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", Map.of("query_string", Map.of("query", keyword)));
        body.put("size", Math.max(1, limit));
        String payload = mapper.writeValueAsString(body);
        HttpResponse<String> response = send(request, "POST",
                "/" + encode(index) + "/_search", payload, "application/json");
        JsonNode root = parse(response.body());
        JsonNode hits = root == null ? null : root.path("hits").get("hits");
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> columns = new ArrayList<>();
        if (hits != null && hits.isArray()) {
            for (JsonNode hit : hits) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("_id", hit.path("_id").asText(""));
                JsonNode source = hit.get("_source");
                if (source != null && source.isObject()) {
                    source.fields().forEachRemaining(entry -> row.put(entry.getKey(),
                            entry.getValue().isValueNode() ? entry.getValue().asText()
                                    : entry.getValue().toString()));
                }
                rows.add(row);
            }
        }
        // 列取所有命中的键并集（文档字段不固定）
        for (Map<String, Object> row : rows) {
            for (String column : row.keySet()) {
                if (!columns.contains(column)) {
                    columns.add(column);
                }
            }
        }
        long total = root == null ? rows.size() : root.path("hits").path("total").path("value").asLong(rows.size());
        return MiddlewareQueryResult.of(columns, rows, false, total, System.currentTimeMillis() - start);
    }

    /**
     * 从 `_search` 响应里取 hits 数组。
     */
    private JsonNode hitsOf(String body) throws Exception {
        JsonNode root = parse(body);
        if (root == null) {
            return null;
        }
        JsonNode hits = root.path("hits").get("hits");
        return hits != null && hits.isArray() ? hits : null;
    }

    /**
     * 发一次 HTTP 请求（Basic 鉴权，账号密码为空时不发）。
     */
    private HttpResponse<String> send(MiddlewareConnectRequest request, String method, String path,
                                      String body, String contentType) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl(request) + path))
                .timeout(HTTP_TIMEOUT);
        if (StringUtils.isNotBlank(request.username())) {
            String raw = request.username() + ":" + (request.password() == null ? "" : request.password());
            builder.header("Authorization",
                    "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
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
     * 基础地址。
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
     * 宽松解析 long（`_cat` 返回的计数是字符串）。
     */
    private static long parseLong(String text) {
        try {
            return Long.parseLong(text.trim());
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /**
     * 路径段编码。
     */
    private static String encode(String segment) {
        return java.net.URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}