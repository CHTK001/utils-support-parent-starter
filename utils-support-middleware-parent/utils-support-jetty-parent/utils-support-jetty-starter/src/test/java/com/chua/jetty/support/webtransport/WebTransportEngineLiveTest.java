package com.chua.jetty.support.webtransport;

import com.chua.common.support.network.server.ServerSetting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真实引擎验收：Java 监管 + Rust `wtransport` 侧车 + 自签 TLS + 真实 WebTransport 客户端。
 *
 * <p>需要两个二进制（由本机 `cargo build --release` 产出，路径经环境变量传入）：
 * <ul>
 *   <li>{@code WT_SIDECAR_BIN} — `wt-sidecar.exe`（引擎）</li>
 *   <li>{@code WT_CLIENT_BIN} — `wt-client.exe`（客户端）</li>
 * </ul>
 * 未设置时跳过（不冒充通过）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class WebTransportEngineLiveTest {

    /**
     * 事件等待上限（毫秒）
     */
    private static final long AWAIT_MILLIS = 20_000L;

    /**
     * 引擎 UDP 端口
     */
    private static final int UDP_PORT = 14433;

    /**
     * 清理系统属性
     */
    @AfterEach
    void clearProperties() {
        List<String> keys = List.of("sidecar", "cert", "key", "bridge-port", "start-timeout", "max-sessions",
                "origins", "self-signed", "url", "insecure");
        for (String key : keys) {
            System.clearProperty(WebTransportSettings.PREFIX + key);
        }
    }

    /**
     * 真实 QUIC/HTTP3 往返：客户端发 `ping`，服务端回 `pong`。
     *
     * @throws Exception 启动或断言失败
     */
    @Test
    void realEngineRoundTrip() throws Exception {
        String sidecarBin = System.getenv("WT_SIDECAR_BIN");
        String clientBin = System.getenv("WT_CLIENT_BIN");
        assumeTrue(sidecarBin != null && clientBin != null,
                "WT_SIDECAR_BIN / WT_CLIENT_BIN 未设置，跳过真实引擎验收");

        System.setProperty(WebTransportSettings.PREFIX + "sidecar", sidecarBin);
        System.setProperty(WebTransportSettings.PREFIX + "self-signed", "true");
        System.setProperty(WebTransportSettings.PREFIX + "start-timeout", "20000");
        System.setProperty(WebTransportSettings.PREFIX + "max-sessions", "8");

        ServerSetting setting = new ServerSetting();
        setting.setHost("127.0.0.1");
        setting.setPort(UDP_PORT);

        AtomicReference<String> sid = new AtomicReference<>();
        List<String> messages = new CopyOnWriteArrayList<>();
        WebTransportServer server = new WebTransportServer(setting);
        server.addListener(new WebTransportListener() {
            @Override
            public void onOpen(WebTransportSession session) {
                sid.set(session.getId());
            }

            @Override
            public void onMessage(WebTransportSession session, byte[] payload) {
                messages.add(new String(payload, StandardCharsets.UTF_8));
            }
        });

        server.start();
        Process client = null;
        try {
            assertTrue(server.isRunning());
            assertEquals(UDP_PORT, server.getPort());

            client = new ProcessBuilder(clientBin, "https://127.0.0.1:" + UDP_PORT)
                    .redirectErrorStream(true)
                    .start();

            Process process = client;
            await(() -> sid.get() != null && messages.contains("ping"),
                    "未收到客户端 ping（引擎/桥/客户端任一环失败）");

            assertTrue(server.send(sid.get(), "pong".getBytes(StandardCharsets.UTF_8)));
            assertTrue(process.waitFor(AWAIT_MILLIS, TimeUnit.MILLISECONDS), "客户端未在时限内退出");
            String output = readAll(process);
            assertTrue(output.contains("pong"), "客户端未收到 pong，输出: " + output);
        } finally {
            if (client != null) {
                client.destroyForcibly();
            }
            server.stop();
        }
        assertFalse(server.isRunning());
    }

    /**
     * 读取进程全部输出。
     *
     * @param process 进程
     * @return 输出文本
     * @throws IOException 读取失败
     */
    private static String readAll(Process process) throws IOException {
        byte[] bytes = process.getInputStream().readAllBytes();
        assertNotNull(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 真实客户端 ↔ 真实服务端：`WebTransportClient` 发 `hello-client`，服务端回 `world-server`。
     *
     * @throws Exception 启动或断言失败
     */
    @Test
    void realClientServerRoundTrip() throws Exception {
        String sidecarBin = System.getenv("WT_SIDECAR_BIN");
        assumeTrue(sidecarBin != null, "WT_SIDECAR_BIN 未设置，跳过客户端真实链路验收");

        System.setProperty(WebTransportSettings.PREFIX + "sidecar", sidecarBin);
        System.setProperty(WebTransportSettings.PREFIX + "self-signed", "true");
        System.setProperty(WebTransportSettings.PREFIX + "start-timeout", "20000");

        ServerSetting setting = new ServerSetting();
        setting.setHost("127.0.0.1");
        setting.setPort(UDP_PORT + 1);

        AtomicReference<String> serverSid = new AtomicReference<>();
        List<String> serverMessages = new CopyOnWriteArrayList<>();
        WebTransportServer server = new WebTransportServer(setting);
        server.addListener(new WebTransportListener() {
            @Override
            public void onOpen(WebTransportSession session) {
                serverSid.set(session.getId());
            }

            @Override
            public void onMessage(WebTransportSession session, byte[] payload) {
                serverMessages.add(new String(payload, StandardCharsets.UTF_8));
            }
        });

        System.setProperty(WebTransportSettings.PREFIX + "url", "https://127.0.0.1:" + (UDP_PORT + 1));
        System.setProperty(WebTransportSettings.PREFIX + "insecure", "true");

        List<String> clientMessages = new CopyOnWriteArrayList<>();
        WebTransportClient client = new WebTransportClient();
        client.addListener(new WebTransportListener() {
            @Override
            public void onMessage(WebTransportSession session, byte[] payload) {
                clientMessages.add(new String(payload, StandardCharsets.UTF_8));
            }
        });

        server.start();
        try {
            client.connect();
            assertTrue(client.isConnected());
            await(() -> serverSid.get() != null, "客户端未在服务端建立会话");

            assertTrue(client.sendText("hello-client"));
            await(() -> serverMessages.contains("hello-client"), "服务端未收到客户端消息: " + serverMessages);

            assertTrue(server.send(serverSid.get(), "world-server".getBytes(StandardCharsets.UTF_8)));
            await(() -> clientMessages.contains("world-server"), "客户端未收到服务端消息: " + clientMessages);
        } finally {
            client.close();
            server.stop();
        }
        assertFalse(client.isConnected());
    }

    /**
     * 轮询等待条件成立。
     *
     * @param condition 条件
     * @param message   超时信息
     * @throws InterruptedException 等待被中断
     */
    private static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + AWAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50L);
        }
        assertTrue(condition.getAsBoolean(), message);
    }
}
