package com.chua.weaviate.support;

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
 * Weaviate 向量库管理面 SPI 实现（{@link MiddlewareClientProvider}，SPI 名 {@code weaviate}）。
 *
 * <p><b>能力定位是「浏览」而不是「检索」</b>：Weaviate 的相似度搜索走 GraphQL
 * （{@code nearText} / {@code nearVector}）并依赖文本向量化模块，管理台无法可靠构造，
 * 因此这里只提供类（class）与对象（object）的浏览，不伪装关键词搜索。</p>
 *
 * <h2>查询表达式</h2>
 * <ul>
 *   <li>{@code classes} —— schema 里的类列表；</li>
 *   <li>{@code info} —— 当前类的属性定义；</li>
 *   <li>{@code objects} —— 当前类前 N 个对象（含 properties）；</li>
 *   <li>其它文本 —— 明确返回「不支持按文本检索」并给出可用表达式。</li>
 * </ul>
 *
 * <p><b>凭据</b>：Weaviate Cloud 用 {@code Authorization: Bearer <apiKey>}；
 * 本地实例通常无鉴权，此时不发送头。</p>
 *
 * <p><b>未实测</b>：本机没有 Weaviate 实例，真实类/对象链路未联调；
 * 单元测试用本地 HTTP 桩覆盖解析与失败降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(MiddlewareClientProvider.SPI_NAME)
public class WeaviateClientProvider implements MiddlewareClientProvider {

    /**
     * 默认 HTTP 端口
     */
    private static final int DEFAULT_PORT = 8080;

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
        return "weaviate";
    }

    @Override
    public String displayName() {
        return "Weaviate 向量数据库";
    }

    @Override
    public int defaultPort() {
        return DEFAULT_PORT;
    }

    @Override
    public MiddlewareCapability capability() {
        return new MiddlewareCapability(
                true, true, true, true,
                "类 (Classes)", "对象 (Objects)",
                "输入查询：classes / info / objects（不支持按文本检索：相似度搜索走 GraphQL）",
                "只读查询支持 classes（类列表）、info（当前类属性）、"
                        + "objects（前 N 个对象）；**不支持**按文本检索");
    }

    @Override
    public MiddlewareTestResult test(MiddlewareConnectRequest request) {
        try {
            HttpResponse<String> response = send(request, "GET", "/v1/meta", null, null);
            JsonNode root = parse(response.body());
            String version = root == null ? "" : root.path("version").asText("");
            String hostname = root == null ? "" : root.path("hostname").asText("");
            return MiddlewareTestResult.ok(version.isEmpty() ? "ok" : version,
                    "Weaviate (" + hostname + ")");
        } catch (Exception e) {
            return MiddlewareTestResult.fail(String.valueOf(e.getMessage()));
        }
    }

    @Override
    public List<MiddlewareTreeNode> listTopNodes(MiddlewareConnectRequest request) {
        List<MiddlewareTreeNode> nodes = new ArrayList<>();
        try {
            HttpResponse<String> response = send(request, "GET", "/v1/schema", null, null);
            JsonNode classes = parse(response.body()).path("classes");
            if (classes == null || !classes.isArray()) {
                return nodes;
            }
            for (JsonNode clazz : classes) {
                String name = clazz.path("class").asText("");
                if (name.isEmpty()) {
                    continue;
                }
                long count = clazz.path("vectorIndexConfig").path("points").asLong(0);
                nodes.add(new MiddlewareTreeNode(name, name,
                        clazz.path("vectorizer").asText(""), count > 0 ? count : null));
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
            for (JsonNode object : objects(parentKey, request, 50)) {
                String id = object.path("id").asText("");
                if (!id.isEmpty()) {
                    nodes.add(new MiddlewareTreeNode(id, id, object.path("class").asText(""), null));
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
            return MiddlewareQueryResult.fail("查询表达式为空。支持：classes / info / objects");
        }
        String cmd = expression.trim();
        long start = System.currentTimeMillis();
        try {
            if (cmd.equalsIgnoreCase("classes")) {
                return queryClasses(request, limit, start);
            }
            if (cmd.equalsIgnoreCase("info")) {
                return queryInfo(request, start);
            }
            if (cmd.equalsIgnoreCase("objects")) {
                return queryObjects(request, limit, start);
            }
            return MiddlewareQueryResult.fail(
                    "Weaviate 不支持按文本检索：相似度搜索走 GraphQL（nearText/nearVector），"
                            + "依赖向量化模块。可用表达式：classes / info / objects");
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
                    "/v1/objects/" + encode(scope) + "/" + encode(key) + "?include=vector", null, null);
            JsonNode root = parse(response.body());
            if (root == null || root.isMissingNode()) {
                return null;
            }
            return new MiddlewareDocument("对象 " + key,
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root),
                    Map.of("class", scope, "id", key));
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 类列表。
     */
    private MiddlewareQueryResult queryClasses(MiddlewareConnectRequest request, int limit, long start)
            throws Exception {
        HttpResponse<String> response = send(request, "GET", "/v1/schema", null, null);
        JsonNode classes = parse(response.body()).path("classes");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (classes != null && classes.isArray()) {
            int max = Math.max(1, limit);
            for (JsonNode clazz : classes) {
                if (rows.size() >= max) {
                    break;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("class", clazz.path("class").asText(""));
                row.put("vectorizer", clazz.path("vectorizer").asText(""));
                row.put("description", clazz.path("description").asText(""));
                rows.add(row);
            }
        }
        return MiddlewareQueryResult.of(List.of("class", "vectorizer", "description"), rows, false,
                rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 当前类的属性定义。
     */
    private MiddlewareQueryResult queryInfo(MiddlewareConnectRequest request, long start) throws Exception {
        String className = request.database();
        if (StringUtils.isBlank(className)) {
            return MiddlewareQueryResult.fail("未指定类（数据源的 database 字段）");
        }
        JsonNode classes = parse(send(request, "GET", "/v1/schema", null, null).body()).path("classes");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (classes != null && classes.isArray()) {
            for (JsonNode clazz : classes) {
                if (!className.equalsIgnoreCase(clazz.path("class").asText(""))) {
                    continue;
                }
                JsonNode properties = clazz.path("properties");
                if (properties.isArray()) {
                    for (JsonNode property : properties) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("class", className);
                        row.put("property", property.path("name").asText(""));
                        row.put("dataType", property.path("dataType").toString());
                        rows.add(row);
                    }
                }
                break;
            }
        }
        return MiddlewareQueryResult.of(List.of("class", "property", "dataType"), rows, false,
                rows.size(), System.currentTimeMillis() - start);
    }

    /**
     * 当前类的前 N 个对象。
     */
    private MiddlewareQueryResult queryObjects(MiddlewareConnectRequest request, int limit, long start)
            throws Exception {
        String className = request.database();
        if (StringUtils.isBlank(className)) {
            return MiddlewareQueryResult.fail("未指定类（数据源的 database 字段）");
        }
        List<JsonNode> objects = objects(className, request, limit);
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> columns = new ArrayList<>();
        for (JsonNode object : objects) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", object.path("id").asText(""));
            JsonNode properties = object.get("properties");
            if (properties != null && properties.isObject()) {
                properties.fields().forEachRemaining(entry -> row.put(entry.getKey(),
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
     * 取某个类的前 N 个对象。
     */
    private List<JsonNode> objects(String className, MiddlewareConnectRequest request, int limit)
            throws Exception {
        HttpResponse<String> response = send(request, "GET",
                "/v1/objects?class=" + encode(className) + "&limit=" + Math.max(1, limit), null, null);
        JsonNode objects = parse(response.body()).path("objects");
        List<JsonNode> out = new ArrayList<>();
        if (objects != null && objects.isArray()) {
            for (JsonNode object : objects) {
                out.add(object);
            }
        }
        return out;
    }

    /**
     * 发一次 HTTP 请求（Weaviate Cloud 用 Bearer，本地无鉴权时不发头）。
     */
    private HttpResponse<String> send(MiddlewareConnectRequest request, String method, String path,
                                      String body, String contentType) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl(request) + path))
                .timeout(HTTP_TIMEOUT);
        if (StringUtils.isNotBlank(request.password())) {
            builder.header("Authorization", "Bearer " + request.password());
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
     * 解析 JSON，空响应返回空对象（避免调用方 NPE）。
     */
    private JsonNode parse(String body) throws Exception {
        if (StringUtils.isBlank(body)) {
            return mapper.createObjectNode();
        }
        JsonNode node = mapper.readTree(body);
        return node == null ? mapper.createObjectNode() : node;
    }

    /**
     * 路径段编码。
     */
    private static String encode(String segment) {
        return java.net.URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}