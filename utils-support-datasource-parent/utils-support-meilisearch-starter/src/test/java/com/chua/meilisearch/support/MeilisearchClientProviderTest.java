package com.chua.meilisearch.support;

import com.chua.datasource.support.middleware.MiddlewareClientProvider;
import com.chua.datasource.support.middleware.MiddlewareConnectRequest;
import com.chua.datasource.support.middleware.MiddlewareQueryResult;
import com.chua.datasource.support.middleware.MiddlewareTestResult;
import com.chua.datasource.support.middleware.MiddlewareTreeNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MeilisearchClientProvider} 门户测试：用本地 HTTP 桩替代真实 Meilisearch，
 * 断言健康检查、索引/文档列表、搜索与失败降级。
 *
 * @author CH
 * @since 4.0.0.51
 */
class MeilisearchClientProviderTest {

    /**
     * Meilisearch HTTP 桩：按路径返回预置 JSON，并记录请求路径与 Authorization 头。
     */
    private static final class FakeMeili implements AutoCloseable {

        private final HttpServer server;
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> authHeaders = new CopyOnWriteArrayList<>();
        private final List<String> bodies = new CopyOnWriteArrayList<>();

        FakeMeili() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                paths.add(exchange.getRequestURI().getPath()
                        + (exchange.getRequestURI().getQuery() == null ? "" : "?" + exchange.getRequestURI().getQuery()));
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                authHeaders.add(auth == null ? "" : auth);
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String body = respond(exchange.getRequestURI().getPath());
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
        }

        private String respond(String path) {
            if (path.equals("/health")) {
                return "{\"status\":\"available\"}";
            }
            if (path.equals("/indexes")) {
                return "{\"results\":[{\"uid\":\"movies\",\"primaryKey\":\"id\","
                        + "\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-02T00:00:00Z\"}],"
                        + "\"limit\":100}";
            }
            if (path.endsWith("/documents")) {
                return "{\"results\":[{\"id\":1,\"title\":\"A\"},{\"id\":2,\"title\":\"B\"}],"
                        + "\"offset\":0,\"limit\":50,\"total\":2}";
            }
            if (path.endsWith("/stats")) {
                return "{\"numberOfDocuments\":2,\"isIndexing\":false,"
                        + "\"fieldDistribution\":{\"id\":2,\"title\":2}}";
            }
            if (path.endsWith("/search")) {
                return "{\"hits\":[{\"id\":1,\"title\":\"A\"}],\"estimatedTotalHits\":1}";
            }
            if (path.contains("/documents/")) {
                return "{\"id\":1,\"title\":\"A\"}";
            }
            return "{}";
        }

        String address() {
            return "127.0.0.1:" + server.getAddress().getPort();
        }

        int port() {
            return server.getAddress().getPort();
        }

        String lastPath() {
            return paths.isEmpty() ? "" : paths.get(paths.size() - 1);
        }

        String lastAuth() {
            return authHeaders.isEmpty() ? "" : authHeaders.get(authHeaders.size() - 1);
        }

        String lastBody() {
            return bodies.isEmpty() ? "" : bodies.get(bodies.size() - 1);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeMeili fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * 连接测试：/health 的 status 决定成功，且 masterKey 走 Bearer。
     */
    @Test
    void testReadsHealthAndSendsBearerKey() throws Exception {
        fake = new FakeMeili();
        MeilisearchClientProvider provider = new MeilisearchClientProvider();
        MiddlewareTestResult result = provider.test(request());
        assertTrue(result.connected(), "health=available 必须判定连通，实际 " + result.message());
        assertTrue(fake.lastPath().startsWith("/health"), "必须请求 /health，实际 " + fake.lastPath());
        assertEquals("Bearer master-key", fake.lastAuth(), "必须用 Bearer 传 masterKey");
    }

    /**
     * 顶层节点：索引列表按 uid 渲染。
     */
    @Test
    void listTopNodesReadsIndexes() throws Exception {
        fake = new FakeMeili();
        MeilisearchClientProvider provider = new MeilisearchClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listTopNodes(request());
        assertEquals(1, nodes.size());
        assertEquals("movies", nodes.get(0).key());
        assertTrue(fake.lastPath().startsWith("/indexes"), "必须请求 /indexes，实际 " + fake.lastPath());
    }

    /**
     * 子节点：索引下文档 id 列表。
     */
    @Test
    void listChildrenReadsDocuments() throws Exception {
        fake = new FakeMeili();
        MeilisearchClientProvider provider = new MeilisearchClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listChildren(request(), "movies");
        assertEquals(2, nodes.size(), "文档必须映射为子节点，实际 " + nodes);
        assertTrue(fake.lastPath().contains("/indexes/movies/documents"),
                "必须请求文档列表，实际 " + fake.lastPath());
    }

    /**
     * 查询：indexes / stats / 关键词搜索三条分支。
     */
    @Test
    void queryDispatchesThreeBranches() throws Exception {
        fake = new FakeMeili();
        MeilisearchClientProvider provider = new MeilisearchClientProvider();

        MiddlewareQueryResult indexes = provider.query(request(), "indexes", 10);
        assertEquals(1, indexes.rows().size());
        assertEquals("movies", indexes.rows().get(0).get("uid"));

        MiddlewareQueryResult stats = provider.query(request(), "stats", 10);
        assertEquals(1, stats.rows().size());
        assertEquals(2L, stats.rows().get(0).get("numberOfDocuments"));

        MiddlewareQueryResult search = provider.query(request(), "A", 5);
        assertEquals(1, search.rows().size());
        assertEquals("1", search.rows().get(0).get("id"));
        assertTrue(fake.lastPath().contains("/indexes/movies/search"), "关键词必须走搜索端点");
        assertTrue(fake.lastBody().contains("\"q\":\"A\""), "搜索体必须带关键词，实际 " + fake.lastBody());
    }

    /**
     * 详情：按文档 id 取完整内容；非法入参返回 null。
     */
    @Test
    void documentReadsById() throws Exception {
        fake = new FakeMeili();
        MeilisearchClientProvider provider = new MeilisearchClientProvider();
        assertNotNull(provider.document(request(), "movies", "1"));
        assertTrue(fake.lastPath().contains("/indexes/movies/documents/1"),
                "必须请求文档详情，实际 " + fake.lastPath());
        assertNull(provider.document(request(), "", "1"), "缺少索引必须返回 null");
        assertNull(provider.document(request(), "movies", ""), "缺少 id 必须返回 null");
    }

    /**
     * 失败降级：地址不可达时 test 返回失败对象、查询返回 fail 而不是抛异常。
     */
    @Test
    void unreachableHostDegrades() {
        MeilisearchClientProvider provider = new MeilisearchClientProvider();
        MiddlewareConnectRequest dead = MiddlewareConnectRequest.of("127.0.0.1", 1, "movies", "u", "master-key");
        MiddlewareTestResult result = provider.test(dead);
        assertFalse(result.connected(), "不可达必须返回 connected=false");
        assertNotNull(result.message(), "失败必须带原因");

        MiddlewareQueryResult query = provider.query(dead, "indexes", 10);
        assertFalse(query.message().isEmpty(), "查询失败必须写入 message 而不是抛异常");
        assertEquals(0, query.rowCount());
    }

    /**
     * SPI 索引可达性与其声明。
     */
    @Test
    void spiIndexAndMetadata() throws Exception {
        try (var in = MeilisearchClientProvider.class.getClassLoader().getResourceAsStream(
                "META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider")) {
            assertTrue(in != null, "SPI 索引缺失：meilisearch 将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("meilisearch=com.chua.meilisearch.support.MeilisearchClientProvider"));
        }
        MeilisearchClientProvider provider = new MeilisearchClientProvider();
        assertEquals("meilisearch", provider.name());
        assertEquals(7700, provider.defaultPort());
        assertTrue(provider.capability().querySupported());
    }

    /**
     * 构造连接请求。
     */
    private MiddlewareConnectRequest request() {
        return MiddlewareConnectRequest.of("127.0.0.1", fake.port(), "movies", "u", "master-key");
    }
}