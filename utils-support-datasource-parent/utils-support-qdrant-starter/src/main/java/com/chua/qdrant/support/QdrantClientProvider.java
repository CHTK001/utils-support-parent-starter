package com.chua.qdrant.support;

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
 * Qdrant 向量库管理面 SPI 实现（{@link MiddlewareClientProvider}，SPI 名 {@code qdrant}）。
 *
 * <p><b>能力定位是「浏览」而不是「检索」</b>：Qdrant 的搜索接口必须提交向量，
 * 而管理台输入的是文本；把文本变成向量需要本模块之外 embedding 服务，因此这里不伪装
 * 关键词搜索，只提供集合列表、集合配置（维度/距离/点数）与前 N 个点位的浏览。</p>
 *
 * <h2>查询表达式</h2>
 * <ul>
 *   <li>{@code collections} —— 集合列表；</li>
 *   <li>{@code info} —— 当前集合配置（向量维度、距离、点数）；</li>
 *   <li>{@code points} —— 当前集合前 N 个点位（scroll）；</li>
 *   <li>其它文本 —— 明确返回「不支持按文本检索」，并提示改用 info/points。</li>
 * </ul>
 *
 * <p><b>凭据</b>：Qdrant 用 {@code api-key} 请求头；数据源的密码字段承载该 Key。</p>
 *
 * <p><b>未实测</b>：本机没有 Qdrant 实例，真实集合/点位链路未联调；
 * 单元测试用本地 HTTP 桩覆盖解析与失败降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(MiddlewareClientProvider.SPI_NAME)
public class QdrantClientProvider implements MiddlewareClientProvider {

    /**
     * 默认 HTTP 端口
     */
    private static final int DEFAULT_PORT = 6333;

    /**
     * API Key 请求头
     */
    private static final String API_KEY_HEADER = "api-key";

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
        return "qdrant";
    }

    @Override
    public String displayName() {
        return "Qdrant 向量数据库";
    }

    @Override
    public int defaultPort() {
        return DEFAULT_PORT;
    }

    @Override
    public MiddlewareCapability capability() {
        return new MiddlewareCapability(
                true, true, true, true,
                "集合 (Collections)", "点位 (Points)",
                "输入查询：collections / info / points（不支持按文本检索：向量检索需 embedding）",
                "只读查询支持 collections（集合列表）、info（当前集合配置）、"
                        + "points（前 N 个点位）；**不支持**按文本检索");
    }

    @Override
    public MiddlewareTestResult test(MiddlewareConnectRequest request) {
        try {
            HttpResponse<String> response = send(request, "GET", "/collections", null, null);
            JsonNode root = parse(response.body());
            JsonNode collections = root == null ? null : root.path("result").get("collections");
            int count = collections != null && collections.isArray() ? collections.size() : 0;
            return MiddlewareTestResult.ok("ok", "Qdrant（" + count + " 个集合）");
        } catch (Exception e) {
            return MiddlewareTestResult.fail(String.valueOf(e.getMessage()));
        }
    }

    @Override
    public List<MiddlewareTreeNode> listTopNodes(MiddlewareConnectRequest request) {
        List<MiddlewareTreeNode> nodes = new ArrayList<>();
        try {
            HttpResponse<String> response = send(request, "GET", "/collections", null, null);
            JsonNode collections = parse(response.body()).path("result").get("collections");
            if (collections == null || !collections.isArray()) {
                return nodes;
            }
            for (JsonNode collection : collections) {
                String name = collection.path("name").asText("");
                if (!name.isEmpty()) {
                    nodes.add(new MiddlewareTreeNode(name, name, "", null));
                }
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
            List<JsonNode> points = scroll(parentKey, request, 50);
            for (JsonNode point : points) {
                String id = stringId(point.path("id"));
                if (!id.isEmpty()) {
                    nodes.add(new MiddlewareTreeNode(id, id, "", null));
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
            return MiddlewareQueryResult.fail("查询表达式为空。支持：collections / info / points");
        }
        String cmd = expression.trim();
        long start = System.currentTimeMillis();
        try {
            if (cmd.equalsIgnoreCase("collections")) {
                return queryCollections(request, limit, start);
            }
            if (cmd.equalsIgnoreCase("info")) {
                return queryInfo(request, start);
            }
            if (cmd.equalsIgnoreCase("points")) {
                return queryPoints(request, limit, start);
            }
            return MiddlewareQueryResult.fail(
                    "Qdrant 不支持按文本检索：搜索必须提交向量（需要 embedding 服务）。"
                            + "可用表达式：collections / info / points");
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
                    "/collections/" + encode(scope) + "/points/" + encode(key) + "?with_payload=true",
                    null, null);
            JsonNode result = parse(response.body()).path("result");
            if (result.isMissingNode() || result.isNull()) {
                return null;
            }
            return new MiddlewareDocument("点位 " + key,
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result),
                    Map.of("collection", scope, "id", key));
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 集合列表。
     */
    private MiddlewareQueryResult queryCollections(MiddlewareConnectRequest request, int limit, long start)
            throws Exception {
        HttpResponse<String> response = send(request, "GET", "/collections", null, null);
        JsonNode collections = parse(response.body()).path("result").get("collections");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (collections != null && collections.isArray()) {
            int max = Math.max(1, limit);
            for (JsonNode collection : collections) {
                if (rows.size() >= max) {
                    break;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", collection.path("name").asText(""));
                rows.add(row);
            }
        }
        return MiddlewareQueryResult.of(List.of("name"), rows, false, rows.size(),
                System.currentTimeMillis() - start);
    }

    /**
     * 当前集合配置。
     */
    private MiddlewareQueryResult queryInfo(MiddlewareConnectRequest request, long start) throws Exception {
        String collection = request.database();
        if (StringUtils.isBlank(collection)) {
            return MiddlewareQueryResult.fail("未指定集合（数据源的 database 字段）");
        }
        HttpResponse<String> response = send(request, "GET",
                "/collections/" + encode(collection), null, null);
        JsonNode result = parse(response.body()).path("result");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!result.isMissingNode()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("status", result.path("status").asText(""));
            row.put("points_count", result.path("points_count").asLong(0));
            row.put("vectors_count", result.path("vectors_count").asLong(0));
            JsonNode vectors = result.path("config").path("params").path("vectors");
            row.put("vector_size", vectors.path("size").asInt(0));
            row.put("distance", vectors.path("distance").asText(""));
            rows.add(row);
        }
        return MiddlewareQueryResult.of(
                List.of("status", "points_count", "vectors_count", "vector_size", "distance"),
                rows, false, rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 前 N 个点位（scroll）。
     */
    private MiddlewareQueryResult queryPoints(MiddlewareConnectRequest request, int limit, long start)
            throws Exception {
        String collection = request.database();
        if (StringUtils.isBlank(collection)) {
            return MiddlewareQueryResult.fail("未指定集合（数据源的 database 字段）");
        }
        List<JsonNode> points = scroll(collection, request, limit);
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> columns = new ArrayList<>();
        for (JsonNode point : points) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", stringId(point.path("id")));
            JsonNode payload = point.get("payload");
            if (payload != null && payload.isObject()) {
                payload.fields().forEachRemaining(entry -> row.put(entry.getKey(),
                        entry.getValue().isValueNode() ? entry.getValue().asText()
                                : entry.getValue().toString()));
            }
            rows.add(row);
        }
        for (Map<String, Object> row : rows) {
            for (String column : row.keySet()) {
                if (!columns.contains(column)) {
                    columns.add(column);
                }
            }
        }
        return MiddlewareQueryResult.of(columns, rows, false, rows.size(),
                System.currentTimeMillis() - start);
    }

    /**
     * scroll 取点位（不带向量，只带 payload）。
     */
    private List<JsonNode> scroll(String collection, MiddlewareConnectRequest request, int limit)
            throws Exception {
        String payload = mapper.writeValueAsString(Map.of(
                "limit", Math.max(1, limit),
                "with_payload", true,
                "with_vector", false));
        HttpResponse<String> response = send(request, "POST",
                "/collections/" + encode(collection) + "/points/scroll", payload, "application/json");
        JsonNode points = parse(response.body()).path("result").get("points");
        List<JsonNode> out = new ArrayList<>();
        if (points != null && points.isArray()) {
            for (JsonNode point : points) {
                out.add(point);
            }
        }
        return out;
    }

    /**
     * 发一次 HTTP 请求（Qdrant 用 {@code api-key} 头）。
     */
    private HttpResponse<String> send(MiddlewareConnectRequest request, String method, String path,
                                      String body, String contentType) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl(request) + path))
                .timeout(HTTP_TIMEOUT);
        if (StringUtils.isNotBlank(request.password())) {
            builder.header(API_KEY_HEADER, request.password());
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
        JsonNode node = mapper.readTree(body);
        return node == null ? mapper.createObjectNode() : node;
    }

    /**
     * 点位 id 可能是数字或字符串，统一转文本。
     */
    private static String stringId(JsonNode id) {
        if (id == null || id.isNull() || id.isMissingNode()) {
            return "";
        }
        return id.isNumber() ? String.valueOf(id.asLong()) : id.asText("");
    }

    /**
     * 路径段编码。
     */
    private static String encode(String segment) {
        return java.net.URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}