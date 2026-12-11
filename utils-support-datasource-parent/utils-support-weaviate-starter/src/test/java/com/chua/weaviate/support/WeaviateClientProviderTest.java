package com.chua.weaviate.support;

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
 * {@link WeaviateClientProvider} 门户测试：用本地 HTTP 桩替代真实 Weaviate，
 * 断言类/对象浏览、属性定义、Bearer 头与「不支持文本检索」的显式降级。
 *
 * @author CH
 * @since 4.0.0.51
 */
class WeaviateClientProviderTest {

    /**
     * Weaviate HTTP 桩。
     */
    private static final class FakeWeaviate implements AutoCloseable {

        private final HttpServer server;
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> auths = new CopyOnWriteArrayList<>();

        FakeWeaviate() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                paths.add(exchange.getRequestURI().getPath()
                        + (exchange.getRequestURI().getQuery() == null
                        ? "" : "?" + exchange.getRequestURI().getQuery()));
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                auths.add(auth == null ? "" : auth);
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
            if (path.equals("/v1/meta")) {
                return "{\"hostname\":\"weaviate-1\",\"version\":\"1.24.0\"}";
            }
            if (path.equals("/v1/schema")) {
                return "{\"classes\":[{\"class\":\"Article\",\"vectorizer\":\"none\","
                        + "\"description\":\"文章\",\"properties\":["
                        + "{\"name\":\"title\",\"dataType\":[\"text\"]},"
                        + "{\"name\":\"body\",\"dataType\":[\"text\"]}]}]}";
            }
            if (path.equals("/v1/objects")) {
                return "{\"objects\":["
                        + "{\"id\":\"u1\",\"class\":\"Article\",\"properties\":{\"title\":\"A\"}},"
                        + "{\"id\":\"u2\",\"class\":\"Article\",\"properties\":{\"title\":\"B\"}}],"
                        + "\"totalResults\":2}";
            }
            if (path.startsWith("/v1/objects/")) {
                return "{\"id\":\"u1\",\"class\":\"Article\",\"properties\":{\"title\":\"A\"}}";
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

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeWeaviate fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * 连接测试：/v1/meta 的 version 与 hostname，Bearer 必须带上。
     */
    @Test
    void testReadsMetaWithBearer() throws Exception {
        fake = new FakeWeaviate();
        WeaviateClientProvider provider = new WeaviateClientProvider();
        MiddlewareTestResult result = provider.test(request());
        assertTrue(result.connected(), "可达必须判定连通，实际 " + result.message());
        assertEquals("1.24.0", result.version());
        assertTrue(result.detail().contains("weaviate-1"), "detail 必须带 hostname，实际 " + result.detail());
        assertEquals("Bearer api-key", fake.lastAuth(), "必须用 Bearer 鉴权");
    }

    /**
     * 顶层节点：schema 里的类。
     */
    @Test
    void listTopNodesReadsClasses() throws Exception {
        fake = new FakeWeaviate();
        WeaviateClientProvider provider = new WeaviateClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listTopNodes(request());
        assertEquals(1, nodes.size());
        assertEquals("Article", nodes.get(0).key());
    }

    /**
     * 子节点：类下对象 id。
     */
    @Test
    void listChildrenReadsObjects() throws Exception {
        fake = new FakeWeaviate();
        WeaviateClientProvider provider = new WeaviateClientProvider();
        List<MiddlewareTreeNode> nodes = provider.listChildren(request(), "Article");
        assertEquals(2, nodes.size());
        assertEquals("u1", nodes.get(0).key());
        assertTrue(fake.lastPath().contains("/v1/objects?class=Article"), "实际 " + fake.lastPath());
    }

    /**
     * 查询：classes / info / objects 三条分支，文本检索显式拒绝。
     */
    @Test
    void queryDispatchesAndRejectsTextSearch() throws Exception {
        fake = new FakeWeaviate();
        WeaviateClientProvider provider = new WeaviateClientProvider();

        MiddlewareQueryResult classes = provider.query(request(), "classes", 10);
        assertEquals(1, classes.rows().size());
        assertEquals("Article", classes.rows().get(0).get("class"));

        MiddlewareQueryResult info = provider.query(request(), "info", 10);
        assertEquals(2, info.rows().size(), "两个属性必须都列出，实际 " + info.rows());
        assertEquals("title", info.rows().get(0).get("property"));

        MiddlewareQueryResult objects = provider.query(request(), "objects", 10);
        assertEquals(2, objects.rows().size());
        assertEquals("u1", objects.rows().get(0).get("id"));
        assertEquals("A", objects.rows().get(0).get("title"));

        MiddlewareQueryResult text = provider.query(request(), "hello", 10);
        assertFalse(text.message().isEmpty(), "文本检索必须显式拒绝");
        assertTrue(text.message().contains("不支持按文本检索"), "提示必须说明原因，实际 " + text.message());
    }

    /**
     * 详情：按 class + id 取对象；缺参返回 null。
     */
    @Test
    void documentReadsObject() throws Exception {
        fake = new FakeWeaviate();
        WeaviateClientProvider provider = new WeaviateClientProvider();
        assertNotNull(provider.document(request(), "Article", "u1"));
        assertTrue(fake.lastPath().contains("/v1/objects/Article/u1"), "实际 " + fake.lastPath());
        assertNull(provider.document(request(), "", "u1"));
        assertNull(provider.document(request(), "Article", ""));
    }

    /**
     * 失败降级：不可达时 test 失败、查询写 message。
     */
    @Test
    void unreachableHostDegrades() {
        WeaviateClientProvider provider = new WeaviateClientProvider();
        MiddlewareConnectRequest dead = MiddlewareConnectRequest.of("127.0.0.1", 1, "Article", "", "k");
        assertFalse(provider.test(dead).connected());
        MiddlewareQueryResult query = provider.query(dead, "classes", 10);
        assertFalse(query.message().isEmpty());
        assertEquals(0, query.rowCount());
    }

    /**
     * SPI 索引与元数据。
     */
    @Test
    void spiIndexAndMetadata() throws Exception {
        try (var in = WeaviateClientProvider.class.getClassLoader().getResourceAsStream(
                "META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider")) {
            assertTrue(in != null, "SPI 索引缺失：weaviate 将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("weaviate=com.chua.weaviate.support.WeaviateClientProvider"));
        }
        WeaviateClientProvider provider = new WeaviateClientProvider();
        assertEquals("weaviate", provider.name());
        assertEquals(8080, provider.defaultPort());
        assertTrue(provider.capability().querySupported());
    }

    /**
     * 构造连接请求（类名放 database，apiKey 放 password）。
     */
    private MiddlewareConnectRequest request() {
        return MiddlewareConnectRequest.of("127.0.0.1", fake.port(), "Article", "", "api-key");
    }
}