package com.chua.http.support.engine;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 传输层与采集层测试：{@link HttpDataTransfer} 只发请求、{@link HttpDataCollector} 只编排采集。
 *
 * <p>真实链路：本机 {@link HttpTestGateway}（JDK HttpServer + H2 内存库）承接 SQL-over-HTTP，
 * 不 mock 产品逻辑。另用裸 {@link ServerSocket} 验证「查询重试一次 / 写不重试」，
 * 用独立 HttpServer 验证认证头透传。</p>
 */
class HttpDataTransferCollectorTest {

    private HttpTestGateway gateway;
    private HttpDataTransfer transfer;
    private HttpDataCollector collector;

    @BeforeEach
    void setUp() throws Exception {
        gateway = new HttpTestGateway("jdbc:h2:mem:httplayer" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        gateway.initSchema("CREATE TABLE t (id INT PRIMARY KEY, name VARCHAR(32))");
        HttpDataParamterParser.ParsedDataSource parsed =
                HttpDataParamterParser.parseDataSource(gateway.baseUrl() + "/demo", "user-1", "secret-1");
        transfer = new HttpDataTransfer(parsed);
        collector = new HttpDataCollector(transfer);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (transfer != null) {
            transfer.close();
        }
        if (gateway != null) {
            gateway.close();
        }
    }

    private static Object cell(Map<String, Object> row, String column) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(column)) {
                return e.getValue();
            }
        }
        throw new AssertionError("列不存在: " + column + "，实际列=" + row.keySet());
    }

    private static long longCell(Map<String, Object> row, String column) {
        return ((Number) cell(row, column)).longValue();
    }

    @Test
    void collectQueryReturnsParsedRows() {
        HttpDataParser.ParsedResult result = collector.collectQuery(
                HttpDataParamterParser.parseSql("select count(*) as total from t"));

        assertEquals(1, result.rows().size());
        assertEquals(0L, longCell(result.rows().get(0), "total"), "空表计数为 0，且列名大小写不敏感");
    }

    @Test
    void collectUpdateWritesThenQuerySeesIt() {
        int affected = collector.collectUpdate(
                HttpDataParamterParser.parseSql("insert into t values (?, ?)", 1, "Alice"));
        assertEquals(1, affected, "写语句返回真实受影响行数");

        HttpDataParser.ParsedResult after = collector.collectQuery(
                HttpDataParamterParser.parseSql("select id, name from t where id = ?", 1));
        assertEquals(1, after.rows().size());
        assertEquals("Alice", cell(after.rows().get(0), "name"), "写入的数据必须能被后续查询读回");
    }

    @Test
    void collectBatchReturnsPerGroupCounts() {
        int[] counts = collector.collectBatch("insert into t values (?, ?)",
                List.of(new Object[]{1, "a"}, new Object[]{2, "b"}, new Object[]{3, "c"}));

        assertArrayEquals(new int[]{1, 1, 1}, counts, "批量结果按组顺序返回");
        assertEquals(3L, longCell(collector.collectQuery(
                HttpDataParamterParser.parseSql("select count(*) as total from t")).rows().get(0), "total"));
    }

    @Test
    void transferSendsAuthHeadersAndJsonBody() throws Exception {
        AtomicReference<Headers> captured = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/query", ex -> {
            captured.set(ex.getRequestHeaders());
            path.set(ex.getRequestURI().getPath());
            byte[] body = "{\"columns\":[],\"rows\":[],\"total\":0}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        HttpDataTransfer authTransfer = null;
        try {
            int port = server.getAddress().getPort();
            authTransfer = new HttpDataTransfer(HttpDataParamterParser.parseDataSource(
                    "http://127.0.0.1:" + port + "/demo", "tok-9", "pw-9"));
            HttpDataTransfer.RawResponse raw = authTransfer.query("select 1", List.of());

            assertEquals(200, raw.status());
            assertEquals("/query", path.get(), "查询必须打到 /query 端点");
            assertNotNull(captured.get());
            assertEquals("tok-9", captured.get().getFirst("x-oauth-token"), "用户名作为访问令牌头透传");
            assertEquals("Bearer pw-9", captured.get().getFirst("Authorization"), "密码作为 Bearer 令牌透传");
            assertTrue(String.valueOf(captured.get().getFirst("Content-Type")).contains("application/json"));
        } finally {
            if (authTransfer != null) {
                authTransfer.close();
            }
            server.stop(0);
        }
    }

    @Test
    void queryRetriesOnceButWriteDoesNot() throws Exception {
        try (CloserSocket closer = new CloserSocket()) {
            HttpDataTransfer raw = new HttpDataTransfer(
                    HttpDataParamterParser.parseDataSource(closer.baseUrl() + "/demo", null, null));
            try {
                assertThrows(IllegalStateException.class, () -> raw.query("select 1", List.of()),
                        "连接被对端关闭时应抛出传输异常");
                assertTrue(closer.accepted() >= 2, "查询允许重试一次，连接应被建立至少 2 次，实际=" + closer.accepted());

                int before = closer.accepted();
                assertThrows(IllegalStateException.class, () -> raw.execute("update t set name='x'", List.of()));
                assertEquals(before + 1, closer.accepted(), "写语句不盲重试：只建立 1 次连接");
            } finally {
                raw.close();
            }
        }
    }

    @Test
    void closedTransferRejectsRequests() {
        transfer.close();
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> transfer.query("select 1", List.of()));
        assertTrue(ex.getMessage().contains("已关闭"), ex.getMessage());
    }

    @Test
    void metaEndpointParsedAsQuery() {
        HttpDataParser.ParsedResult meta = HttpDataParser.parseQuery(transfer.meta());
        assertEquals("meta-ok", cell(meta.rows().get(0), "name"), "协议可选端点 /meta 的响应同样走解析层");
    }

    /** 只接受连接并立即关闭的假对端：制造传输层异常，统计被连接次数。 */
    private static final class CloserSocket implements AutoCloseable {

        private final ServerSocket server;
        private final AtomicInteger accepted = new AtomicInteger();

        CloserSocket() throws IOException {
            this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket ignored = server.accept()) {
                        accepted.incrementAndGet();
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "http-closer-socket");
            thread.setDaemon(true);
            thread.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        int accepted() {
            return accepted.get();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
