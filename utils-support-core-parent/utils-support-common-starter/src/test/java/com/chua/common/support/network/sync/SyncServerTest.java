package com.chua.common.support.network.sync;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.SyncServer;
import com.chua.common.support.network.server.SyncServerListener;
import com.chua.common.support.network.sync.impl.TcpSyncClient;
import com.chua.common.support.network.sync.impl.TcpSyncServer;
import com.chua.common.support.network.sync.impl.UdpSyncClient;
import com.chua.common.support.network.sync.impl.UdpSyncServer;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SyncServer} / {@link SyncClient} 门户测试：本机回环 TCP 的真实消息链路。
 *
 * <p>门户口径：调用方经 {@code ServiceProvider.getNewExtension("tcp", setting)} 建服务端、
 * 用 {@code TcpSyncClient(serverUrl)} 连接，靠 {@code send / send(clientId,...) /
 * getConnectedClients / addListener} 收发与观测；断言落在
 * 「连得上、消息到得了、断开看得见」。</p>
 *
 * <p>本测试覆盖 common 自带的 4 个传输实现中的 TCP 全链路（HTTP/WS/UDP 的
 * 消息帧协议相同，传输层由各自实现；UDP 无连接语义不支持 getConnectedClients 级断言）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SyncServerTest {

    /**
     * 空闲端口。
     *
     * @return 端口
     * @throws Exception IO 异常
     */
    private static int freePort() throws Exception {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /**
     * 注册表：4 个传输实现可按名（带参）取到，且 getProtocol 自洽。
     */
    @Test
    void registryExposesAllTransports() {
        ServiceProvider<SyncServer> serverProvider = ServiceProvider.of(SyncServer.class);
        ServerSetting setting = new ServerSetting();
        setting.setHost("127.0.0.1");
        setting.setPort(0);
        for (String name : new String[]{"tcp", "udp", "http", "websocket"}) {
            SyncServer server = serverProvider.getNewExtension(name, setting);
            assertNotNull(server, "服务端实现未注册: " + name);
            assertNotNull(server.getProtocol(), "getProtocol 不得为 null: " + name);
            assertFalse(server.getProtocol().isBlank(), "getProtocol 不得为空: " + name);
        }

        ServiceProvider<SyncClient> clientProvider = ServiceProvider.of(SyncClient.class);
        for (String name : new String[]{"tcp", "udp", "http", "websocket"}) {
            SyncClient client = clientProvider.getNewExtension(name,
                    "client-" + name, "tcp://127.0.0.1:1");
            assertNotNull(client, "客户端实现未注册: " + name);
        }
    }

    /**
     * TCP 全链路：连接事件 → 客户端发消息服务端收到 → 服务端定向推送客户端收到 → 断开后清册。
     *
     * @throws Exception IO 异常
     */
    @Test
    void tcpRoundTripCarriesBothDirections() throws Exception {
        int port = freePort();
        ServerSetting setting = new ServerSetting();
        setting.setHost("127.0.0.1");
        setting.setPort(port);
        TcpSyncServer server = new TcpSyncServer(setting);

        CountDownLatch connected = new CountDownLatch(1);
        CountDownLatch message = new CountDownLatch(1);
        AtomicReference<String> gotTopic = new AtomicReference<>();
        AtomicReference<String> gotMessage = new AtomicReference<>();
        server.addListener(new SyncServerListener() {
            @Override
            public void onClientConnected(String clientId, java.util.Map<String, Object> metadata) {
                connected.countDown();
            }

            @Override
            public void onMessage(String clientId, String topic, Object msg) {
                gotTopic.set(topic);
                gotMessage.set(String.valueOf(msg));
                message.countDown();
            }
        });
        server.start();
        try {
            TcpSyncClient client = new TcpSyncClient("sync-test-client", "tcp://127.0.0.1:" + port);
            client.connect();
            try {
                assertTrue(client.isConnected(), "connect 后必须处于连接态");
                assertEquals("sync-test-client", client.getClientId());
                assertTrue(connected.await(10, TimeUnit.SECONDS), "服务端必须收到连接事件");
                assertEquals(List.of("sync-test-client"), server.getConnectedClients(),
                        "客户端必须出现在连接清单里");

                client.send("greet", "hello-sync");
                assertTrue(message.await(10, TimeUnit.SECONDS), "客户端消息必须到达服务端");
                assertEquals("greet", gotTopic.get());
                assertEquals("hello-sync", gotMessage.get());

                ConcurrentLinkedQueue<String> inbox = new ConcurrentLinkedQueue<>();
                client.subscribe("push", (topic, msg) -> inbox.add(String.valueOf(msg)));
                server.send("sync-test-client", "push", "server-push");
                assertTrue(awaitValue(inbox, "server-push", 10),
                        "服务端定向推送必须到达客户端: " + inbox);
            } finally {
                client.close();
            }

            assertTrue(awaitGone(server, "sync-test-client", 10),
                    "客户端断开后必须从连接清单移除");
        } finally {
            server.close();
        }
    }

    /**
     * UDP：客户端发消息，服务端必须收到（无连接语义，不查连接清单）。
     *
     * @throws Exception IO 异常
     */
    @Test
    void udpCarriesClientToServerMessages() throws Exception {
        int port = freePort();
        ServerSetting setting = new ServerSetting();
        setting.setHost("127.0.0.1");
        setting.setPort(port);
        UdpSyncServer server = new UdpSyncServer(setting);

        CountDownLatch message = new CountDownLatch(1);
        AtomicReference<String> gotMessage = new AtomicReference<>();
        server.addListener(new SyncServerListener() {
            @Override
            public void onMessage(String clientId, String topic, Object msg) {
                gotMessage.set(String.valueOf(msg));
                message.countDown();
            }
        });
        server.start();
        try {
            UdpSyncClient client = new UdpSyncClient("udp-client", "udp://127.0.0.1:" + port);
            client.connect();
            client.send("udp-topic", "udp-payload");
            assertTrue(message.await(10, TimeUnit.SECONDS), "UDP 消息必须到达服务端");
            assertEquals("udp-payload", gotMessage.get());
            client.close();
        } finally {
            server.close();
        }
    }

    /**
     * 等待队列中出现指定值。
     *
     * @param queue  队列
     * @param value 期望值
     * @param secs  秒数
     * @return 是否出现
     * @throws InterruptedException 中断
     */
    private static boolean awaitValue(ConcurrentLinkedQueue<String> queue, String value, int secs)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(secs);
        while (System.nanoTime() < deadline) {
            if (queue.contains(value)) {
                return true;
            }
            Thread.sleep(50);
        }
        return queue.contains(value);
    }

    /**
     * 等待客户端从连接清单消失。
     *
     * @param server   服务端
     * @param clientId 客户端
     * @param secs     秒数
     * @return 是否消失
     * @throws InterruptedException 中断
     */
    private static boolean awaitGone(TcpSyncServer server, String clientId, int secs)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(secs);
        while (System.nanoTime() < deadline) {
            if (!server.getConnectedClients().contains(clientId)) {
                return true;
            }
            Thread.sleep(50);
        }
        return !server.getConnectedClients().contains(clientId);
    }
}
