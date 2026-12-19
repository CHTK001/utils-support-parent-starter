package com.chua.jetty.support.webtransport;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.Server;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WebTransport 新协议的门户测试：SPI 发现、配置 fail-fast、桥行协议与引擎进程生命周期。
 *
 * <p>真实 QUIC/HTTP/3 引擎不在本仓库（Jetty 12.1 没有 WT 帧层），因此进程侧用
 * {@link FakeWebTransportEngine} 作为「外部不可控依赖」的替身：它只实现引擎侧的
 * {@code READY} 握手与桥行协议，不模拟产品逻辑。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class WebTransportServerPortalTest {

    /**
     * 事件等待上限（毫秒）
     */
    private static final long AWAIT_MILLIS = 5_000L;

    /**
     * 轮询间隔（毫秒）
     */
    private static final long POLL_MILLIS = 25L;

    /**
     * 清理系统属性，避免污染其它用例
     */
    @AfterEach
    void clearProperties() {
        List<String> keys = List.of("sidecar", "cert", "key", "bridge-port", "start-timeout", "max-sessions", "origins", "self-signed");
        for (String key : keys) {
            System.clearProperty(WebTransportSettings.PREFIX + key);
        }
    }

    /**
     * SPI 能按名取到实现，且缺引擎配置时 fail-fast。
     */
    @Test
    void spiRegistrationAndFailFast() {
        Server server = ServiceProvider.of(Server.class).getNewExtension("webtransport", new ServerSetting());
        assertNotNull(server, "webtransport Server SPI 未注册（检查 META-INF/extensions 索引）");
        assertEquals(ProtocolType.HTTP, server.getProtocolType(), "WebTransport 承载在 HTTP/3，协议族应为 HTTP");
        assertEquals("webtransport", server.getProtocol(), "协议名必须覆写为 webtransport");

        IllegalStateException error = assertThrows(IllegalStateException.class, server::start,
                "缺少插件配置时必须抛可读错误，而不是静默启动");
        assertTrue(error.getMessage().contains("WebTransport"), "错误文案应指明 WebTransport: " + error.getMessage());
        assertFalse(server.isRunning());
    }

    /**
     * 桥行协议：OPEN / MSG / CLOSE / SEND / REJECT 全链路。
     *
     * @throws Exception 连接或读写失败
     */
    @Test
    void bridgeProtocolRoundTrip() throws Exception {
        WebTransportSettings settings = new WebTransportSettings();
        settings.setBridgePort(0);
        settings.setMaxSessions(1);

        List<String> events = new CopyOnWriteArrayList<>();
        WebTransportBridge bridge = new WebTransportBridge(settings);
        bridge.addListener(new WebTransportListener() {
            @Override
            public void onOpen(WebTransportSession session) {
                events.add("open:" + session.getId() + ":" + session.getPeer() + ":" + session.getOrigin());
            }

            @Override
            public void onMessage(WebTransportSession session, byte[] payload) {
                events.add("msg:" + session.getId() + ":" + new String(payload, StandardCharsets.UTF_8));
            }

            @Override
            public void onClose(WebTransportSession session, int code, String reason) {
                events.add("close:" + session.getId() + ":" + code + ":" + reason);
            }
        });
        bridge.start();
        try (Socket engine = new Socket(InetAddress.getLoopbackAddress(), bridge.getPort())) {
            engine.setSoTimeout((int) AWAIT_MILLIS);
            OutputStream out = engine.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8));

            writeLine(out, "OPEN s1 " + encode("192.0.2.10:5555") + " " + encode("https://app.test"));
            writeLine(out, "MSG s1 " + encode("hello-bridge"));
            await(() -> events.size() >= 2, "桥未在时限内上报 open/message: " + events);
            assertTrue(events.contains("open:s1:192.0.2.10:5555:https://app.test"), events.toString());
            assertTrue(events.contains("msg:s1:hello-bridge"), events.toString());
            assertEquals(1, bridge.getSessions().size());

            assertTrue(bridge.send("s1", "pong".getBytes(StandardCharsets.UTF_8)), "服务端发送应写出到引擎");
            String sent = in.readLine();
            assertNotNull(sent);
            assertTrue(sent.startsWith("SEND s1 "), "引擎应收到 SEND，实际: " + sent);
            assertEquals("pong", new String(Base64.getDecoder().decode(sent.substring("SEND s1 ".length())),
                    StandardCharsets.UTF_8));

            writeLine(out, "OPEN s2 " + encode("-") + " " + encode("-"));
            String rejected = in.readLine();
            assertNotNull(rejected);
            assertTrue(rejected.startsWith("REJECT s2"), "会话上限命中应回 REJECT，实际: " + rejected);
            assertEquals(1, bridge.getSessions().size(), "被拒会话不能进入会话表");

            writeLine(out, "CLOSE s1 1000 " + encode("bye"));
            await(() -> events.stream().anyMatch(item -> item.startsWith("close:s1:")),
                    "桥未上报关闭事件: " + events);
            assertTrue(events.contains("close:s1:1000:bye"), events.toString());
            await(() -> bridge.getSessions().isEmpty(), "关闭后会话表应清空");
        } finally {
            bridge.close();
        }
    }

    /**
     * 引擎进程监管：拉起替身进程、等 READY、收发消息、停止后回收。
     *
     * @throws Exception 启动或断言失败
     */
    @Test
    void sidecarLifecycleWithFakeEngine() throws Exception {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        assertNotNull(classpath, "无法取得测试 classpath");

        System.setProperty(WebTransportSettings.PREFIX + "sidecar",
                "java -cp " + classpath + " " + FakeWebTransportEngine.class.getName());
        System.setProperty(WebTransportSettings.PREFIX + "cert", "target/wt-test/cert.pem");
        System.setProperty(WebTransportSettings.PREFIX + "key", "target/wt-test/key.pem");
        System.setProperty(WebTransportSettings.PREFIX + "start-timeout", "20000");
        System.setProperty(WebTransportSettings.PREFIX + "max-sessions", "8");

        ServerSetting setting = new ServerSetting();
        setting.setHost("127.0.0.1");
        setting.setPort(14433);

        List<String> events = new CopyOnWriteArrayList<>();
        WebTransportServer server = new WebTransportServer(setting);
        server.addListener(new WebTransportListener() {
            @Override
            public void onMessage(WebTransportSession session, byte[] payload) {
                events.add("msg:" + new String(payload, StandardCharsets.UTF_8));
            }
        });

        server.start();
        try {
            assertTrue(server.isRunning(), "引擎就绪后服务端应处于运行态");
            assertEquals(14433, server.getPort(), "端口应回写为引擎上报的 READY 端口");
            assertTrue(server.getBridgePort() > 0, "桥端口应已绑定");
            await(() -> events.contains("msg:hello-engine"), "未收到引擎首帧: " + events);

            assertTrue(server.send("s1", "ping".getBytes(StandardCharsets.UTF_8)), "发送应写出到引擎");
            await(() -> events.contains("msg:ping"), "引擎未回显 SEND: " + events);
        } finally {
            server.stop();
        }
        assertFalse(server.isRunning(), "停止后不应仍为运行态");
        assertEquals(0, server.getSessions().size(), "停止后会话表应清空");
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
            Thread.sleep(POLL_MILLIS);
        }
        assertTrue(condition.getAsBoolean(), message);
    }

    /**
     * 向流写一行并刷新。
     *
     * @param out  输出流
     * @param line 行内容
     * @throws Exception 写失败
     */
    private static void writeLine(OutputStream out, String line) throws Exception {
        out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Base64 编码字段。
     *
     * @param value 原始值
     * @return 编码结果
     */
    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
