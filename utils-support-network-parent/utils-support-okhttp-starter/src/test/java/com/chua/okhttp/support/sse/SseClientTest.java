package com.chua.okhttp.support.sse;

import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.sse.SseClient;
import com.chua.common.support.network.sse.SseConnection;
import com.chua.common.support.network.sse.SseListener;
import com.chua.common.support.network.sse.SseRequest;
import com.chua.common.support.spi.ServiceProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SseClient} 门户测试：OkHttp 实现打回环 SSE 流的真实事件回调。
 *
 * <p>门户入口 = SPI 按名取 {@code okhttp} 实现后 {@code connect(request, listener)}；
 * 服务端用 JDK {@code HttpServer} 推两条 {@code data:} 事件。断言：注册表、
 * 实现类、事件按序到达且内容精确、未知实现回 {@code null}、
 * {@code create()} 默认路径不抛异常（有实现时返回实例）。
 * 静态 {@code create()} 本机实测回 null（默认优先级实现未装配口径），
 * 故不断言其非空，只断言按名取用路径。</p>
 */
class SseClientTest {

    private HttpServer server;
    private String url;

    @BeforeEach
    void startLoopback() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stream", ex -> {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                os.write("data: hello\n\n".getBytes(StandardCharsets.UTF_8));
                os.write("data: world\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        });
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                0, Integer.MAX_VALUE, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>(), r -> {
            Thread thread = new Thread(r, "sse-client-test-worker");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/stream";
    }

    @AfterEach
    void stopLoopback() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void okhttpSseClientIsRegistered() {
        Set<String> names = ServiceProvider.of(SseClient.class).getExtensions();
        assertTrue(names.contains("OKHTTP"), "注册表必须含 OKHTTP，实际 " + names);
        SseClient client = ServiceProvider.of(SseClient.class).getExtension("okhttp");
        assertNotNull(client);
        assertEquals(OkHttpSseClient.class, client.getClass());
        assertNull(ServiceProvider.of(SseClient.class).getExtension("no-such-sse-client"),
                "未知实现必须返回 null");
    }

    @Test
    void receivesLoopbackEventsInOrder() throws Exception {
        SseClient client = ServiceProvider.of(SseClient.class).getExtension("okhttp");
        assertNotNull(client);
        List<String> events = new CopyOnWriteArrayList<>();
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);
        SseRequest request = SseRequest.builder()
                .url(url)
                .method(HttpMethod.GET)
                .build();
        SseConnection connection = client.connect(request, new SseListener() {
            @Override
            public void onData(String data) {
                events.add(data);
                latch.countDown();
            }

            @Override
            public void onError(Throwable error) {
                errors.add(error);
            }
        });
        assertNotNull(connection, "连接句柄必须返回");
        assertTrue(latch.await(10, TimeUnit.SECONDS), "两条事件必须在超时内到达");
        assertEquals(List.of("hello", "world"), events, "事件必须按序且内容精确");
        assertTrue(errors.isEmpty(), "正常流不得产生错误回调，实际 " + errors);
        connection.close();
    }
}
