package com.chua.qdrant.support;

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
 * {@link QdrantClientProvider} 门户测试：用本地 HTTP 桩替代真实 Qdrant，
 * 断言集合/点位浏览、info、apikey 头与「不支持文本检索」的显式降级。
 *
 * @author CH
 * @since 4.0.0.51
 */
class QdrantClientProviderTest {

    /**
     * Qdrant HTTP 桩。
     */
    private static final class FakeQdrant implements AutoCloseable {

        private final HttpServer server;
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> apiKeys = new CopyOnWriteArrayList<>();
        private final List<String> bodies = new CopyOnWriteArrayList<>();

        FakeQdrant() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                paths.add(exchange.getRequestURI().getPath());
                String key = exchange.getRequestHeaders().getFirst("api-key");
                apiKeys.add(key == null ? "" : key);
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] bytes = respond(exchange.getRequestURI().getPath()).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
        }

        private String respond(String path) {
            if (path.equals("/collections")) {
                return "{\"result\":{\"collections\":[{\"name\":\"docs\"}]},\"status\":\"ok\"}";
            }
            if (path.equals("/collections/docs")) {
                return "{\"result\":{\"status\":\"green\",\"points_count\":12,\"vectors_count\":12,"
                        + "\"config\":{\"params\":{\"vectors\":{\"size\":768,\"distance\":\"Cosine\"}}}},"
                        + "\"status\":\"ok\"}";
            }
            if (path.endsWith("/points/scroll")) {
                return "{\"result\":{\"points\":["
                        + "{\"id\":1,\"payload\":{\"title\":\"A\"}},"
                        + "{\"id\":2,\"payload\":{\"title\":\"B\"}}],\"next_page_offset\":null},"
                        + "\"status\":\"ok\"}";
            }
            if (path.contains("/points/")) {
                return "{\"result\":{\"id\":1,\"payload\":{\"title\":\"A\"}},\"status\":\"ok\"}";
            }
            return "{\"result\":{},\"status\":\"ok\"}";
        }

        int port() {
            return server.getAddress().getPort();
        }

        String lastPath() {
            return paths.isEmpty() ? "" : paths.get(paths.size() - 1);
        }

        String lastApiKey() {
            return apiKeys.isEmpty() ? "" : apiKeys.get(apiKeys.size() - 1);
        }

        String lastBody() {
            return bodies.isEmpty() ? "" : bodies.get(bodies.size() - 1);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeQdrant fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * 连接测试：/collections 可达即成功，api-key 必须带上。
     */
    @Test
    void testReadsCollectionsWithApiKey() throws Exception {
        fake = new FakeQdrant();
        QdrantClientProvider provider = new QdrantClientProvider();
        MiddlewareTestResult result = provider.test(request());
        assertTrue(result.connected(), "可达必须判定连通，实际 " + result.message());
        assertTrue(result.detail().contains("1 个集合"), "detail 必须带出集合数，实际 " + result.detail());
        assertTrue(fake.lastPath().equals("/collections"), "实际 " + fake.lastPath());
        assertEquals("secret-key", fake.lastApiKey(), "必须用 api-key 头");
    }

    /**
     * 顶层节点：集合名。
     */
    @Test
    void listTopNodesReadsCollections() throws Exception {
        fake = new FakeQdrant();
        QdrantClientProvider provider = new QdrantClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listTopNodes(request());
        assertEquals(1, nodes.size());
        assertEquals("docs", nodes.get(0).key());
    }

    /**
     * 子节点：scroll 取点位 id。
     */
    @Test
    void listChildrenScrollsPoints() throws Exception {
        fake = new FakeQdrant();
        QdrantClientProvider provider = new QdrantClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listChildren(request(), "docs");
        assertEquals(2, nodes.size(), "两个点位必须都映射，实际 " + nodes);
        assertEquals("1", nodes.get(0).key(), "数字 id 必须转文本");
        assertTrue(fake.lastPath().endsWith("/points/scroll"), "实际 " + fake.lastPath());
        assertTrue(fake.lastBody().contains("\"with_vector\":false"), "scroll 不应拉向量，实际 " + fake.lastBody());
    }

    /**
     * 查询：collections / info / points 三条分支，文本检索显式拒绝。
     */
    @Test
    void queryDispatchesAndRejectsTextSearch() throws Exception {
        fake = new FakeQdrant();
        QdrantClientProvider provider = new QdrantClientProvider();

        MiddlewareQueryResult collections = provider.query(request(), "collections", 10);
        assertEquals(1, collections.rows().size());
        assertEquals("docs", collections.rows().get(0).get("name"));

        MiddlewareQueryResult info = provider.query(request(), "info", 10);
        assertEquals(1, info.rows().size());
        assertEquals(768, info.rows().get(0).get("vector_size"));
        assertEquals("Cosine", info.rows().get(0).get("distance"));
        assertEquals(12L, info.rows().get(0).get("points_count"));

        MiddlewareQueryResult points = provider.query(request(), "points", 10);
        assertEquals(2, points.rows().size());
        assertEquals("1", points.rows().get(0).get("id"));
        assertEquals("A", points.rows().get(0).get("title"));

        MiddlewareQueryResult text = provider.query(request(), "hello", 10);
        assertFalse(text.message().isEmpty(), "文本检索必须显式拒绝");
        assertTrue(text.message().contains("不支持按文本检索"), "提示必须说明原因，实际 " + text.message());
    }

    /**
     * 详情：按点位 id 取 payload；缺参返回 null。
     */
    @Test
    void documentReadsPoint() throws Exception {
        fake = new FakeQdrant();
        QdrantClientProvider provider = new QdrantClientProvider();
        assertNotNull(provider.document(request(), "docs", "1"));
        assertTrue(fake.lastPath().contains("/collections/docs/points/1"), "实际 " + fake.lastPath());
        assertNull(provider.document(request(), "", "1"));
        assertNull(provider.document(request(), "docs", ""));
    }

    /**
     * 失败降级：不可达时 test 失败、查询写 message。
     */
    @Test
    void unreachableHostDegrades() {
        QdrantClientProvider provider = new QdrantClientProvider();
        MiddlewareConnectRequest dead = MiddlewareConnectRequest.of("127.0.0.1", 1, "docs", "", "key");
        assertFalse(provider.test(dead).connected());
        MiddlewareQueryResult query = provider.query(dead, "collections", 10);
        assertFalse(query.message().isEmpty());
        assertEquals(0, query.rowCount());
    }

    /**
     * SPI 索引与元数据。
     */
    @Test
    void spiIndexAndMetadata() throws Exception {
        try (var in = QdrantClientProvider.class.getClassLoader().getResourceAsStream(
                "META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider")) {
            assertTrue(in != null, "SPI 索引缺失：qdrant 将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("qdrant=com.chua.qdrant.support.QdrantClientProvider"));
        }
        QdrantClientProvider provider = new QdrantClientProvider();
        assertEquals("qdrant", provider.name());
        assertEquals(6333, provider.defaultPort());
        assertTrue(provider.capability().querySupported());
        assertTrue(provider.capability().queryDescription().contains("不支持按文本检索")
                        || provider.capability().queryHint().contains("不支持按文本检索"),
                "能力声明必须如实写出限制");
    }

    /**
     * 构造连接请求（集合名放 database，api-key 放 password）。
     */
    private MiddlewareConnectRequest request() {
        return MiddlewareConnectRequest.of("127.0.0.1", fake.port(), "docs", "", "secret-key");
    }
}