package com.chua.cloudflare.support;

import com.chua.cloudflare.support.api.ZoneApi;
import com.chua.common.support.network.client.HttpClientFactory;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cloudflare 客户端门户测试。
 *
 * <p>测试挂在调用方真正使用的门户 {@link CloudflareClient} 上，用本机 {@link HttpServer}
 * 扮演 Cloudflare API v4 网关，走真实 HTTP 全链路（不 mock 产品逻辑），
 * 覆盖鉴权头、结果提取、错误解析、重试、分页聚合与各资源域路径拼装。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class CloudflareClientTest {

    /**
     * 扮演 Cloudflare 网关的本机服务
     */
    private static HttpServer server;

    /**
     * 收到的请求记录（方法 + 路径 + 鉴权头）
     */
    private static final List<String> REQUESTS = new ArrayList<>();

    /**
     * 每个路径的命中次数，用于验证重试
     */
    private static final Map<String, AtomicInteger> HITS = new LinkedHashMap<>();

    /**
     * 测试基础地址
     */
    private static String baseUrl;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", CloudflareClientTest::handle);
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                4, 4, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>()));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/client/v4";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * 网关处理：按路径返回固定响应。
     *
     * @param exchange 交换
     */
    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getQuery();
        String key = exchange.getRequestMethod() + " " + path;
        synchronized (REQUESTS) {
            REQUESTS.add(key + (query == null ? "" : "?" + query));
        }
        synchronized (HITS) {
            HITS.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
        }

        int status = 200;
        String body;
        switch (path) {
            case "/client/v4/zones" -> body = zonesResponse(query);
            case "/client/v4/zones/zone-1" -> body =
                    "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":{\"id\":\"zone-1\",\"name\":\"example.com\"}}";
            case "/client/v4/zones/missing-zone" -> {
                status = 404;
                body = "{\"success\":false,\"errors\":[{\"code\":7003,\"message\":\"No route for the URI\"}],\"messages\":[]}";
            }
            case "/client/v4/zones/zone-1/settings/development_mode" -> body =
                    "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":{\"id\":\"development_mode\",\"value\":\"off\"}}";
            case "/client/v4/accounts/acc-1/storage/kv/namespaces/ns-1/values/site" -> {
                exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
                write(exchange, 200, "prod-value");
                return;
            }
            case "/client/v4/retry-then-ok" -> {
                if (HITS.get(key).get() < 3) {
                    status = 503;
                    body = "{\"success\":false,\"errors\":[{\"code\":1000,\"message\":\"upstream busy\"}],\"messages\":[]}";
                } else {
                    body = "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":{\"ok\":true}}";
                }
            }
            case "/client/v4/always-500" -> {
                status = 500;
                body = "{\"success\":false,\"errors\":[{\"code\":1000,\"message\":\"boom\"}],\"messages\":[]}";
            }
            default -> {
                status = 404;
                body = "{\"success\":false,\"errors\":[{\"code\":7003,\"message\":\"No route for the URI\"}],\"messages\":[]}";
            }
        }
        write(exchange, status, body);
    }

    /**
     * 构造带分页的 Zone 列表响应。
     *
     * @param query 查询串
     * @return 响应体
     */
    private static String zonesResponse(String query) {
        boolean secondPage = query != null && query.contains("page=2");
        String id = secondPage ? "zone-2" : "zone-1";
        String name = secondPage ? "second.example.com" : "example.com";
        int page = secondPage ? 2 : 1;
        return "{\"success\":true,\"errors\":[],\"messages\":[],"
                + "\"result\":[{\"id\":\"" + id + "\",\"name\":\"" + name + "\"}],"
                + "\"result_info\":{\"page\":" + page + ",\"per_page\":1,\"count\":1,\"total_count\":2,\"total_pages\":2}}";
    }

    /**
     * 写出响应。
     *
     * @param exchange 交换
     * @param status   状态码
     * @param body     响应体
     */
    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /**
     * 构造指向本机网关的配置。
     *
     * @return 配置
     */
    private static CloudflareConfig config() {
        return new CloudflareConfig()
                .setToken("test-token")
                .setAccountId("acc-1")
                .setBaseUrl(baseUrl)
                .setMaxRetries(2)
                .setRetryBackoffMs(1);
    }

    @Test
    void tokenAuthInjectsBearerHeader() {
        Headers[] captured = new Headers[1];
        server.createContext("/client/v4/auth-check", exchange -> {
            captured[0] = exchange.getRequestHeaders();
            write(exchange, 200, "{\"success\":true,\"result\":null}");
        });

        new CloudflareClient(config()).get("/auth-check");

        assertNotNull(captured[0]);
        assertEquals("Bearer test-token", captured[0].getFirst("Authorization"));
        assertEquals("application/json", captured[0].getFirst("Accept"));
        assertNull(captured[0].getFirst("X-Auth-Email"));
    }

    @Test
    void apiKeyAuthUsesEmailAndKeyHeaders() {
        Headers[] captured = new Headers[1];
        server.createContext("/client/v4/auth-key-check", exchange -> {
            captured[0] = exchange.getRequestHeaders();
            write(exchange, 200, "{\"success\":true,\"result\":null}");
        });
        CloudflareConfig config = config().setToken(null)
                .setEmail("user@example.com")
                .setApiKey("global-key");

        new CloudflareClient(config).get("/auth-key-check");

        assertNotNull(captured[0]);
        assertEquals("user@example.com", captured[0].getFirst("X-Auth-Email"));
        assertEquals("global-key", captured[0].getFirst("X-Auth-Key"));
        assertNull(captured[0].getFirst("Authorization"));
    }

    @Test
    void missingCredentialsRejected() {
        CloudflareConfig config = config().setToken(null);
        assertThrows(com.chua.common.support.exception.AuthenticationException.class,
                () -> new CloudflareClient(config));
    }

    @Test
    void resultFieldIsExtracted() {
        Object result = new CloudflareClient(config()).get("/zones/zone-1");
        assertTrue(result instanceof Map<?, ?>);
        assertEquals("example.com", ((Map<?, ?>) result).get("name"));
    }

    @Test
    void errorResponseCarriesStatusAndCode() {
        CloudflareClient client = new CloudflareClient(config());
        CloudflareApiException e = assertThrows(CloudflareApiException.class,
                () -> client.get("/zones/missing-zone"));

        assertEquals(404, e.getStatus());
        assertEquals(7003, e.getFirstErrorCode());
        assertTrue(e.getErrorTexts().getFirst().contains("No route for the URI"));
    }

    @Test
    void retryRecoversFrom5xx() {
        synchronized (HITS) {
            HITS.clear();
        }
        Object result = new CloudflareClient(config()).get("/retry-then-ok");

        assertTrue(result instanceof Map<?, ?>);
        assertEquals(Boolean.TRUE, ((Map<?, ?>) result).get("ok"));
        synchronized (HITS) {
            assertEquals(3, HITS.get("GET /client/v4/retry-then-ok").get());
        }
    }

    @Test
    void retryGivesUpAndRethrows() {
        synchronized (HITS) {
            HITS.clear();
        }
        CloudflareClient client = new CloudflareClient(config());
        CloudflareApiException e = assertThrows(CloudflareApiException.class,
                () -> client.get("/always-500"));

        assertEquals(500, e.getStatus());
        synchronized (HITS) {
            assertEquals(3, HITS.get("GET /client/v4/always-500").get());
        }
    }

    @Test
    void zoneFacadeBuildsPathsAndAggregatesPages() {
        CloudflareClient client = new CloudflareClient(config());
        ZoneApi zones = client.zones();

        CloudflarePage firstPage = zones.list(Map.of("page", "1", "per_page", "1"));
        assertEquals(1, firstPage.size());
        assertEquals(2L, firstPage.totalPages());
        assertTrue(firstPage.hasNext());

        List<Map<String, Object>> all = zones.listAll(Map.of("per_page", "1"));
        assertEquals(2, all.size());
        assertEquals("example.com", all.get(0).get("name"));
        assertEquals("second.example.com", all.get(1).get("name"));
        assertNotNull(zones.get("zone-1"));
    }

    @Test
    void cacheFacadeDelegatesToZoneSettings() {
        CloudflareClient client = new CloudflareClient(config());
        Map<String, Object> setting = client.cache().getDevelopmentMode("zone-1");

        assertEquals("development_mode", setting.get("id"));
        synchronized (REQUESTS) {
            assertTrue(REQUESTS.stream().anyMatch(r ->
                    r.equals("GET /client/v4/zones/zone-1/settings/development_mode")));
        }
    }

    @Test
    void kvValueReadsRawBodyInsteadOfEnvelope() {
        CloudflareClient client = new CloudflareClient(config());
        String value = client.kv().getValue("ns-1", "site");

        assertEquals("prod-value", value);
    }

    @Test
    void kvBulkWriteUsesPutWithArrayBody() {
        server.createContext("/client/v4/accounts/acc-1/storage/kv/namespaces/ns-1/bulk",
                exchange -> {
                    String body = new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8);
                    synchronized (REQUESTS) {
                        REQUESTS.add("BULK " + exchange.getRequestMethod() + " " + body);
                    }
                    write(exchange, 200,
                            "{\"success\":true,\"result\":{\"successful_key_count\":2,\"unsuccessful_keys\":[]}}");
                });

        Map<String, Object> result = new CloudflareClient(config()).kv().bulkWrite("ns-1",
                List.of(Map.of("key", "k1", "value", "v1"),
                        Map.of("key", "k2", "value", "v2")));

        assertEquals(2, result.get("successful_key_count"));
        synchronized (REQUESTS) {
            String recorded = REQUESTS.stream()
                    .filter(r -> r.startsWith("BULK PUT "))
                    .findFirst()
                    .orElseThrow();
            assertTrue(recorded.contains("\"key\":\"k1\""));
            assertTrue(recorded.contains("\"value\":\"v2\""));
        }
    }

    @Test
    void accountScopedFacadesRequireAccountId() {
        CloudflareConfig noAccount = config().setAccountId(null);
        CloudflareClient client = new CloudflareClient(noAccount);

        assertThrows(IllegalStateException.class, () -> client.kv().listNamespaces(null));
        assertThrows(IllegalStateException.class, () -> client.r2().listBuckets(null));
        assertThrows(IllegalStateException.class, () -> client.d1().listDatabases(null));
        assertThrows(IllegalStateException.class, () -> client.pages().listProjects(null));
        assertThrows(IllegalStateException.class, () -> client.tunnels().list(null));
        assertThrows(IllegalStateException.class, () -> client.workers().listScripts(null));
    }

    @Test
    void queryParamsAreUrlEncoded() {
        server.createContext("/client/v4/encoded", exchange -> {
            synchronized (REQUESTS) {
                REQUESTS.add("Q " + exchange.getRequestURI().getRawQuery());
            }
            write(exchange, 200, "{\"success\":true,\"result\":null}");
        });

        new CloudflareClient(config()).get("/encoded", Map.of("name", "a b&c"));

        synchronized (REQUESTS) {
            String query = REQUESTS.stream()
                    .filter(r -> r.startsWith("Q "))
                    .reduce((a, b) -> b)
                    .orElseThrow();
            assertTrue(query.contains("a+b%26c") || query.contains("a%20b%26c"));
        }
    }

    @Test
    void pageFailingEnvelopeThrows() {
        server.createContext("/client/v4/failing-page", exchange -> write(exchange, 200,
                "{\"success\":false,\"errors\":[{\"code\":1000,\"message\":\"bad request\"}],\"messages\":[]}"));

        CloudflareClient client = new CloudflareClient(config());
        CloudflareApiException e = assertThrows(CloudflareApiException.class,
                () -> client.page("/failing-page", null));
        assertEquals(1000, e.getFirstErrorCode());
    }

    @Test
    void pageRecordExposesCursorForCursorPaging() {
        CloudflarePage page = CloudflarePage.from(Map.of(
                "success", true,
                "result", List.of(Map.of("name", "k1")),
                "result_info", Map.of("count", 1, "cursor", "next-cursor")));

        assertEquals("next-cursor", page.cursor());
        assertTrue(page.hasNext());
        assertEquals(1, page.size());
    }

    @Test
    void d1ExportUsesPostWithPollingBody() {
        server.createContext("/client/v4/accounts/acc-1/d1/database/db-1/export", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8);
            synchronized (REQUESTS) {
                REQUESTS.add("EXPORT " + exchange.getRequestMethod() + " " + body);
            }
            write(exchange, 200, "{\"success\":true,\"result\":{\"status\":\"complete\","
                    + "\"at_bookmark\":\"bm\",\"result\":{\"signed_url\":\"https://dl\"}}}");
        });

        Map<String, Object> result = new CloudflareClient(config()).d1()
                .exportDatabase("db-1", Map.of("tables", List.of("users")));

        assertEquals("complete", result.get("status"));
        synchronized (REQUESTS) {
            String recorded = REQUESTS.stream()
                    .filter(r -> r.startsWith("EXPORT "))
                    .findFirst()
                    .orElseThrow();
            assertTrue(recorded.startsWith("EXPORT POST "));
            assertTrue(recorded.contains("\"output_format\":\"polling\""));
            assertTrue(recorded.contains("\"dump_options\""));
        }
    }

    @Test
    void workerRoutesAndUserTokensUseExpectedPaths() {
        server.createContext("/client/v4/zones/zone-1/workers/routes", exchange -> {
            record(exchange);
            write(exchange, 200,
                    "{\"success\":true,\"result\":[{\"id\":\"r1\",\"pattern\":\"example.com/*\",\"script\":\"w\"}]}");
        });
        server.createContext("/client/v4/user/tokens", exchange -> {
            record(exchange);
            write(exchange, 200, "{\"success\":true,\"result\":[]}");
        });
        server.createContext("/client/v4/zones/zone-1/purge_cache", exchange -> {
            record(exchange);
            write(exchange, 200, "{\"success\":true,\"result\":{\"purge_everything\":true}}");
        });

        CloudflareClient client = new CloudflareClient(config());

        client.workers().listRoutes("zone-1");
        client.user().listTokens(null);
        client.zones().purgeAllCache("zone-1");

        synchronized (REQUESTS) {
            java.util.function.Supplier<String> dump = () -> "requests=" + String.join(" | ", REQUESTS);
            assertTrue(REQUESTS.stream().anyMatch(r ->
                    r.equals("GET /client/v4/zones/zone-1/workers/routes")), dump);
            assertTrue(REQUESTS.stream().anyMatch(r ->
                    r.equals("GET /client/v4/user/tokens")), dump);
            assertTrue(REQUESTS.stream().anyMatch(r ->
                    r.startsWith("POST /client/v4/zones/zone-1/purge_cache")), dump);
        }
    }

    /**
     * 记录请求（供注册了专用 context 的桩使用）。
     *
     * @param exchange 交换
     */
    private static void record(HttpExchange exchange) {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getQuery();
        String key = exchange.getRequestMethod() + " " + path;
        synchronized (REQUESTS) {
            REQUESTS.add(key + (query == null ? "" : "?" + query));
        }
        synchronized (HITS) {
            HITS.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
        }
    }

    @Test
    void r2BucketsAreReadFromNestedResultField() {
        server.createContext("/client/v4/accounts/acc-1/r2/buckets", exchange -> {
            record(exchange);
            write(exchange, 200, "{\"success\":true,\"result\":{\"buckets\":["
                    + "{\"name\":\"b1\",\"location\":\"apac\"},"
                    + "{\"name\":\"b2\",\"location\":\"weur\"}]},"
                    + "\"result_info\":{\"per_page\":20,\"total_count\":2}}");
        });

        CloudflareClient client = new CloudflareClient(config());
        CloudflarePage page = client.r2().listBuckets(null);

        assertEquals(2, page.size());
        assertEquals("b1", page.items().getFirst().get("name"));
        assertEquals(2, client.r2().listAllBuckets(null).size());
    }

    @Test
    void globalClientCanBeReusedAcrossFacades() {
        var httpClient = HttpClientFactory.newClient();
        try {
            CloudflareClient client = new CloudflareClient(config(), httpClient);
            assertEquals("zone-1",
                    ((Map<?, ?>) client.get("/zones/zone-1")).get("id"));
        } finally {
            try {
                httpClient.close();
            } catch (Exception ignored) {
                // 关闭失败不影响断言结论
            }
        }
    }
}
