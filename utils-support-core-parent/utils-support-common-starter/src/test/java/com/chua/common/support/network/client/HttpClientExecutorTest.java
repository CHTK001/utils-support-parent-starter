package com.chua.common.support.network.client;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HttpClientExecutor} 门户测试：JDK 执行器经 SPI 名取用并打真实回环。
 *
 * <p>门户入口 = {@code ServiceProvider.of(HttpClientExecutor.class).getExtension("jdk")}
 * 后 {@code execute(ClientRequest.of(url))}；服务端用 JDK {@code HttpServer}
 * 绑回环随机端口，不依赖外网。用例断言落在业务结论上：注册表含 JDK、
 * 未知实现回 {@code null}、JDK 执行器名字与可用态、真实往返状态码与响应体。</p>
 *
 * <p>OkHttp / HttpClient5 两实现不在本模块（无跨模块测试依赖），其真实回环
 * 往返由各自模块的门户探针结论覆盖，本类只断言 JDK 路径。</p>
 */
class HttpClientExecutorTest {

    private HttpServer server;
    private String url;

    @BeforeEach
    void startLoopback() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hello", ex -> {
            byte[] body = ("hello " + ex.getRequestMethod()).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("X-Probe", "1");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                0, Integer.MAX_VALUE, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>(), r -> {
            Thread thread = new Thread(r, "http-client-executor-test-worker");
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
    void jdkExecutorIsRegistered() {
        Set<String> names = ServiceProvider.of(HttpClientExecutor.class).getExtensions();
        assertTrue(names.contains("JDK"), "注册表必须含 JDK，实际 " + names);
        HttpClientExecutor executor = ServiceProvider.of(HttpClientExecutor.class).getExtension("jdk");
        assertNotNull(executor);
        assertEquals(JdkHttpClientExecutor.class, executor.getClass());
        assertEquals("jdk", executor.getName());
        assertTrue(executor.isAvailable());
        assertNull(ServiceProvider.of(HttpClientExecutor.class).getExtension("no-such-executor"),
                "未知实现必须返回 null");
    }

    @Test
    void jdkExecutorRoundTripsAgainstLoopback() throws Exception {
        HttpClientExecutor executor = ServiceProvider.of(HttpClientExecutor.class).getExtension("jdk");
        assertNotNull(executor);
        ClientResponse response = executor.execute(ClientRequest.of(url));
        assertEquals(200, response.getStatusCode(), "回环服务状态码必须为 200");
        assertEquals("hello GET", new String(response.getBody(), StandardCharsets.UTF_8),
                "响应体必须与服务端写入完全一致");
    }
}
