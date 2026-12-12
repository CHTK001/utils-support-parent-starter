package com.chua.httpclient.support.executor;

import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.spi.HttpClientExecutor;
import com.chua.common.support.spi.ServiceProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HttpClient5 执行器门户测试：经 SPI 按名取实现并打真实回环。
 *
 * <p>门户入口 = {@code ServiceProvider.of(HttpClientExecutor.class).getExtension("httpclient5")}，
 * 服务端用 JDK {@code HttpServer} 绑回环随机端口。断言：注册表含 HTTPCLIENT5、
 * 实现类与名字、可用态、真实往返状态码与响应体。</p>
 */
class HttpClient5ExecutorTest {

    private HttpServer server;
    private String url;

    @BeforeEach
    void startLoopback() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hello", ex -> {
            byte[] body = ("hello " + ex.getRequestMethod()).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                0, Integer.MAX_VALUE, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>(), r -> {
            Thread thread = new Thread(r, "httpclient5-executor-test-worker");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hello";
    }

    @AfterEach
    void stopLoopback() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void httpClient5ExecutorIsRegisteredAndNamed() {
        Set<String> names = ServiceProvider.of(HttpClientExecutor.class).getExtensions();
        assertTrue(names.contains("HTTPCLIENT5"), "注册表必须含 HTTPCLIENT5，实际 " + names);
        HttpClientExecutor executor = ServiceProvider.of(HttpClientExecutor.class).getExtension("httpclient5");
        assertNotNull(executor);
        assertEquals(HttpClient5Executor.class, executor.getClass());
        assertEquals("httpclient5", executor.getName());
        assertTrue(executor.isAvailable());
    }

    @Test
    void httpClient5ExecutorRoundTripsAgainstLoopback() throws Exception {
        HttpClientExecutor executor = ServiceProvider.of(HttpClientExecutor.class).getExtension("httpclient5");
        assertNotNull(executor);
        ClientResponse response = executor.execute(ClientRequest.of(url));
        assertEquals(200, response.getStatusCode(), "回环服务状态码必须为 200");
        assertEquals("hello GET", new String(response.getBody(), StandardCharsets.UTF_8),
                "响应体必须与服务端写入完全一致");
    }
}
