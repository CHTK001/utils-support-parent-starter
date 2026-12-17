package com.chua.nats.support.server;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.datasource.support.middleware.MiddlewareConnectRequest;
import com.chua.datasource.support.middleware.MiddlewareTestResult;
import com.chua.nats.support.client.NatsClient;
import com.chua.nats.support.spi.NatsClientProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 嵌入式 NATS 服务端门户测试：真实 jnats 客户端连真实 TCP 服务端，不 mock 协议。
 *
 * @author CH
 * @since 4.0.0.52
 */
class NatsServerPortalTest {

    private NatsServer server;
    private int port;

    @BeforeEach
    void setUp() {
        server = new NatsServer(ServerSetting.defaults());
        server.getSetting().setHost("127.0.0.1");
        server.getSetting().setPort(0);
        server.start();
        port = server.getPort();
        assertTrue(port > 0, "端口应回填实际监听端口");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void publishAndSubscribeWithWildcard() throws Exception {
        try (NatsClient client = NatsClient.create(url()).start()) {
            ConcurrentLinkedQueue<String> received = new ConcurrentLinkedQueue<>();
            CountDownLatch latch = new CountDownLatch(2);
            client.subscribe().subject("demo.>").onString(body -> {
                received.add(body);
                latch.countDown();
            }).start();
            client.publish().subject("demo.a").body("one").send();
            client.publish().subject("demo.b.c").body("two").send();
            assertTrue(latch.await(5, TimeUnit.SECONDS), "通配订阅应收到两条消息，实际: " + received);
            assertEquals(List.of("one", "two"), List.copyOf(received));
        }
    }

    @Test
    void singleTokenWildcardDoesNotCrossDots() throws Exception {
        try (NatsClient client = NatsClient.create(url()).start()) {
            AtomicInteger matched = new AtomicInteger();
            client.subscribe().subject("a.*").onString(body -> matched.incrementAndGet()).start();
            client.publish().subject("a.b").body("hit").send();
            client.publish().subject("a.b.c").body("miss").send();
            TimeUnit.MILLISECONDS.sleep(500);
            assertEquals(1, matched.get(), "a.* 只应命中 a.b");
        }
    }

    @Test
    void queueGroupDeliversEachMessageOnce() throws Exception {
        try (NatsClient first = NatsClient.create(url()).start();
             NatsClient second = NatsClient.create(url()).start()) {
            AtomicInteger total = new AtomicInteger();
            CountDownLatch latch = new CountDownLatch(10);
            first.subscribe().subject("jobs").queue("workers").onString(body -> {
                total.incrementAndGet();
                latch.countDown();
            }).start();
            second.subscribe().subject("jobs").queue("workers").onString(body -> {
                total.incrementAndGet();
                latch.countDown();
            }).start();
            TimeUnit.MILLISECONDS.sleep(300);
            for (int i = 0; i < 10; i++) {
                first.publish().subject("jobs").body(String.valueOf(i)).send();
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS), "队列组应共收到 10 条");
            assertEquals(10, total.get(), "队列组每条消息只投递一次");
        }
    }

    @Test
    void requestReplyRoundTrip() throws Exception {
        try (NatsClient client = NatsClient.create(url()).start()) {
            client.subscribe().subject("svc.echo").handler(message -> {
                String replyTo = message.getReplyTo();
                if (replyTo != null) {
                    client.publish().subject(replyTo)
                            .body(new String(message.getData(), StandardCharsets.UTF_8)).send();
                }
            }).start();
            TimeUnit.MILLISECONDS.sleep(300);
            String response = client.request("svc.echo", "ping");
            assertEquals("ping", response);
        }
    }

    @Test
    void spiIndexesAreDiscoverable() {
        ClassLoader loader = getClass().getClassLoader();
        assertNotNull(loader.getResource("META-INF/extensions/com.chua.common.support.network.server.Server"),
                "Server 索引应打包");
        assertNotNull(loader.getResource("META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider"),
                "MiddlewareClientProvider 索引应打包");
        assertNotNull(loader.getResource("META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider"),
                "DispatcherProvider 索引应打包");
    }

    @Test
    void providerTestsConnectionAndRejectsQuery() {        NatsClientProvider provider = new NatsClientProvider();
        MiddlewareTestResult result = provider.test(new MiddlewareConnectRequest(0, "probe",
                "127.0.0.1", port, "", "", ""));
        assertTrue(result.connected(), "真实服务端应连通，实际: " + result.message());
        assertTrue(result.version().startsWith("0.1"), "INFO 版本应回传，实际: " + result.version());
        assertTrue(!provider.capability().querySupported(), "NATS 管理面不提供消息查询");
        assertNotNull(provider.query(new MiddlewareConnectRequest(0, "probe",
                "127.0.0.1", port, "", "", ""), "streams", 10).message());
    }

    private String url() {
        return "nats://127.0.0.1:" + port;
    }
}
