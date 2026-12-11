package com.chua.opensearch.support;

import com.chua.datasource.support.middleware.MiddlewareConnectRequest;
import com.chua.datasource.support.middleware.MiddlewareDocument;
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
 * {@link OpensearchClientProvider} 门户测试：用本地 HTTP 桩替代真实 OpenSearch，
 * 断言集群健康、索引/文档列表、搜索与失败降级。
 *
 * @author CH
 * @since 4.0.0.51
 */
class OpensearchClientProviderTest {

    /**
     * OpenSearch HTTP 桩：按路径返回预置 JSON，并记录路径与 Authorization。
     */
    private static final class FakeOpenSearch implements AutoCloseable {

        private final HttpServer server;
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> auths = new CopyOnWriteArrayList<>();
        private final List<String> bodies = new CopyOnWriteArrayList<>();

        FakeOpenSearch() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                paths.add(exchange.getRequestURI().getPath()
                        + (exchange.getRequestURI().getQuery() == null
                        ? "" : "?" + exchange.getRequestURI().getQuery()));
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                auths.add(auth == null ? "" : auth);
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
            if (path.equals("/_cluster/health")) {
                return "{\"cluster_name\":\"opensearch-prod\",\"status\":\"green\","
                        + "\"number_of_nodes\":3,\"active_shards\":10}";
            }
            if (path.equals("/_cat/indices")) {
                return "[{\"health\":\"green\",\"status\":\"open\",\"index\":\"logs-2026\","
                        + "\"docs.count\":\"120\",\"store.size\":\"1.2mb\"}]";
            }
            if (path.endsWith("/_search")) {
                return "{\"hits\":{\"total\":{\"value\":1,\"relation\":\"eq\"},\"hits\":["
                        + "{\"_index\":\"logs-2026\",\"_id\":\"abc\","
                        + "\"_source\":{\"level\":\"ERROR\",\"message\":\"boom\"}}]}}";
            }
            if (path.contains("/_doc/")) {
                return "{\"_index\":\"logs-2026\",\"_id\":\"abc\","
                        + "\"_source\":{\"level\":\"ERROR\",\"message\":\"boom\"}}";
            }
            return "{}";
        }

        int port() {
            return server.getAddress().getPort();
        }

        String lastPath() {
            return paths.isEmpty() ? "" : paths.get(paths.size() - 1);
        }

        String lastAuth() {
            return auths.isEmpty() ? "" : auths.get(auths.size() - 1);
        }

        String lastBody() {
            return bodies.isEmpty() ? "" : bodies.get(bodies.size() - 1);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeOpenSearch fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * 连接测试：集群健康 status 决定成功，Basic 鉴权必须带上。
     */
    @Test
    void testReadsClusterHealthWithBasicAuth() throws Exception {
        fake = new FakeOpenSearch();
        OpensearchClientProvider provider = new OpensearchClientProvider();
        MiddlewareTestResult result = provider.test(request());
        assertTrue(result.connected(), "green 必须判定连通，实际 " + result.message());
        assertTrue(fake.lastPath().startsWith("/_cluster/health"), "实际 " + fake.lastPath());
        assertTrue(fake.lastAuth().startsWith("Basic "), "必须发 Basic 鉴权，实际 " + fake.lastAuth());
    }

    /**
     * 顶层节点：索引列表按 index 渲染，docs.count 作为估算条数。
     */
    @Test
    void listTopNodesReadsIndices() throws Exception {
        fake = new FakeOpenSearch();
        OpensearchClientProvider provider = new OpensearchClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listTopNodes(request());
        assertEquals(1, nodes.size());
        assertEquals("logs-2026", nodes.get(0).key());
        assertEquals(120L, nodes.get(0).estimatedCount());
        assertTrue(fake.lastPath().startsWith("/_cat/indices"), "实际 " + fake.lastPath());
    }

    /**
     * 子节点：索引下文档 id 列表。
     */
    @Test
    void listChildrenReadsDocuments() throws Exception {
        fake = new FakeOpenSearch();
        OpensearchClientProvider provider = new OpensearchClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listChildren(request(), "logs-2026");
        assertEquals(1, nodes.size());
        assertEquals("abc", nodes.get(0).key());
        assertTrue(fake.lastPath().contains("/logs-2026/_search"), "实际 " + fake.lastPath());
    }

    /**
     * 查询：indices / health / 关键词搜索三条分支。
     */
    @Test
    void queryDispatchesThreeBranches() throws Exception {
        fake = new FakeOpenSearch();
        OpensearchClientProvider provider = new OpensearchClientProvider();

        MiddlewareQueryResult indices = provider.query(request(), "indices", 10);
        assertEquals(1, indices.rows().size());
        assertEquals("logs-2026", indices.rows().get(0).get("index"));

        MiddlewareQueryResult health = provider.query(request(), "health", 10);
        assertEquals("green", health.rows().get(0).get("status"));

        MiddlewareQueryResult search = provider.query(request(), "ERROR", 5);
        assertEquals(1, search.rows().size());
        assertEquals("abc", search.rows().get(0).get("_id"));
        assertEquals("ERROR", search.rows().get(0).get("level"));
        assertEquals(1L, search.totalRows());
        assertTrue(fake.lastPath().contains("/logs-2026/_search"), "实际 " + fake.lastPath());
        assertTrue(fake.lastBody().contains("query_string"), "搜索体必须用 query_string，实际 " + fake.lastBody());
    }

    /**
     * 文档详情：取 _source 并美化；非法入参返回 null。
     */
    @Test
    void documentReadsSource() throws Exception {
        fake = new FakeOpenSearch();
        OpensearchClientProvider provider = new OpensearchClientProvider();
        MiddlewareDocument doc = provider.document(request(), "logs-2026", "abc");
        assertNotNull(doc);
        assertTrue(doc.text().contains("boom"), "详情必须包含 _source 内容，实际 " + doc.text());
        assertTrue(fake.lastPath().contains("/logs-2026/_doc/abc"), "实际 " + fake.lastPath());
        assertNull(provider.document(request(), "", "abc"), "缺索引必须返回 null");
        assertNull(provider.document(request(), "logs-2026", ""), "缺 id 必须返回 null");
    }

    /**
     * 失败降级：不可达时 test 返回失败、查询写 message 而不抛异常。
     */
    @Test
    void unreachableHostDegrades() {
        OpensearchClientProvider provider = new OpensearchClientProvider();
        MiddlewareConnectRequest dead = MiddlewareConnectRequest.of("127.0.0.1", 1, "logs", "admin", "admin");
        MiddlewareTestResult result = provider.test(dead);
        assertFalse(result.connected());
        assertNotNull(result.message());

        MiddlewareQueryResult query = provider.query(dead, "indices", 10);
        assertFalse(query.message().isEmpty());
        assertEquals(0, query.rowCount());
    }

    /**
     * SPI 索引与元数据。
     */
    @Test
    void spiIndexAndMetadata() throws Exception {
        try (var in = OpensearchClientProvider.class.getClassLoader().getResourceAsStream(
                "META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider")) {
            assertTrue(in != null, "SPI 索引缺失：opensearch 将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("opensearch=com.chua.opensearch.support.OpensearchClientProvider"));
        }
        OpensearchClientProvider provider = new OpensearchClientProvider();
        assertEquals("opensearch", provider.name());
        assertEquals(9200, provider.defaultPort());
        assertTrue(provider.capability().querySupported());
    }

    /**
     * 构造连接请求。
     */
    private MiddlewareConnectRequest request() {
        return MiddlewareConnectRequest.of("127.0.0.1", fake.port(), "logs-2026", "admin", "admin");
    }
}