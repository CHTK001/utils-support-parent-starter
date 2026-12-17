package com.chua.datalake.support.collector;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 默认主动采集器门户测试（TCP/UDP/HTTP/Engine）。
 *
 * <p>每种采集器都打真实回环端点：TCP 本地 ServerSocket 按行回 JSON、
 * UDP 本地 DatagramSocket 回一报文、HTTP JDK HttpServer 回 JSON 数组、
 * Engine 用内存引擎真实查表。断言落在业务行内容与计数，不 mock 产品逻辑。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DefaultCollectorsPortalTest {

    /**
     * TCP：逐行读响应，JSON 行展开、文本行包 value。
     */
    @Test
    void tcpCollectorDeliversRows() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread echo = new Thread(() -> serveTcp(server), "test-tcp-echo");
            echo.setDaemon(true);
            echo.start();
            List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
            TcpActiveCollector collector = new TcpActiveCollector();
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", server.getLocalPort(),
                    "source", "tcp-src", "interval", 300));
            collector.registerMapping("tcp-src", "p-tcp");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 2, 10_000);
            } finally {
                collector.stop();
            }
            assertTrue(delivered.size() >= 2, "TCP 应至少投递两行，实际=" + delivered.size());
            assertEquals(1, ((Number) delivered.stream()
                    .filter(e -> e.getParsed().containsKey("name")).findFirst().orElseThrow().getParsed().get("id")).intValue());
            assertTrue(delivered.stream().anyMatch(e -> "alpha".equals(e.getParsed().get("name"))),
                    "JSON 行应展开为字段，实际: " + delivered.stream().map(e -> e.getParsed()).toList());
        }
    }

    /**
     * UDP：一问一答，响应 JSON 对象展开成行。
     */
    @Test
    void udpCollectorDeliversRow() throws Exception {
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        try (java.net.DatagramSocket server = new java.net.DatagramSocket(0)) {
            Thread echo = new Thread(() -> serveUdp(server), "test-udp-echo");
            echo.setDaemon(true);
            echo.start();
            UdpActiveCollector collector = new UdpActiveCollector();
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", server.getLocalPort(),
                    "source", "udp-src", "interval", 300, "timeout", 3000));
            collector.registerMapping("udp-src", "p-udp");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 1, 10_000);
            } finally {
                collector.stop();
            }
        }
        assertEquals(42, ((Number) delivered.get(0).getParsed().get("value")).intValue());
    }

    /**
     * HTTP：GET JSON 数组逐元素成行。
     */
    @Test
    void httpCollectorDeliversArrayRows() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/items", exchange -> {
            byte[] body = "[{\"id\":1},{\"id\":2}]".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        HttpActiveCollector collector = new HttpActiveCollector();
        try {
            collector.configure(Map.of(
                    "url", "http://127.0.0.1:" + server.getAddress().getPort() + "/items",
                    "source", "http-src", "interval", 300));
            collector.registerMapping("http-src", "p-http");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 2, 10_000);
            } finally {
                collector.stop();
            }
        } finally {
            server.stop(0);
        }
        assertTrue(delivered.size() >= 2, "数组两元素应各成一行，实际=" + delivered.size());
        assertTrue(delivered.stream().anyMatch(e -> ((Number) e.getParsed().get("id")).intValue() == 2));
    }

    /**
     * Engine：内存引擎真实表查询，行内容与表一致。
     */
    @Test
    void engineCollectorDeliversQueryRows() throws Exception {
        Engine engine = Engine.create("memory");
        org.junit.jupiter.api.Assumptions.assumeTrue(engine != null, "内存引擎未装配时跳过（宿主装 memory 引擎后可跑）");
        engine.executeSql("create table if not exists probe_orders (id int, name varchar)");
        engine.executeSql("insert into probe_orders values (7, 'gamma')");
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        EngineActiveCollector collector = new EngineActiveCollector().withEngine(engine);
        collector.configure(Map.of(
                "sql", "select id, name from probe_orders",
                "source", "engine-src", "interval", 300));
        collector.registerMapping("engine-src", "p-engine");
        collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
        collector.start(0);
        try {
            await(delivered, 1, 10_000);
        } finally {
            collector.stop();
            engine.close();
        }
        assertEquals("gamma", delivered.get(0).getParsed().get("name"));
    }

    /**
     * 配 text 解析器：TCP 的 JSON 行不再展开，原文包 value（解析层接管解码的证据）。
     */
    @Test
    void tcpCollectorWithTextParserKeepsRawLines() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread echo = new Thread(() -> serveTcp(server), "test-tcp-text-parser");
            echo.setDaemon(true);
            echo.start();
            List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
            TcpActiveCollector collector = new TcpActiveCollector();
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", server.getLocalPort(),
                    "source", "tcp-text-src", "parser", "text", "interval", 300));
            collector.registerMapping("tcp-text-src", "p-tcp-text");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 2, 10_000);
            } finally {
                collector.stop();
            }
            assertTrue(delivered.stream().allMatch(e -> e.getParsed().containsKey("value")),
                    "text 解析后每行应只有 value，实际: " + delivered.stream().map(e -> e.getParsed()).toList());
            assertTrue(delivered.stream().anyMatch(e -> "{\"id\":1,\"name\":\"alpha\"}".equals(e.getParsed().get("value"))),
                    "JSON 行应保留原文，实际: " + delivered.stream().map(e -> e.getParsed()).toList());
            assertEquals("text", collector.getStatus().get("parser"));
        }
    }

    /**
     * 配了不存在的解析器名：启动应明确失败，不静默回落缺省。
     */
    @Test
    void unknownParserFailsFast() {
        TcpActiveCollector collector = new TcpActiveCollector();
        collector.configure(Map.of(
                "host", "127.0.0.1", "port", 9100,
                "source", "tcp-bad-src", "parser", "no-such-parser"));
        try {
            collector.start(0);
            org.junit.jupiter.api.Assertions.fail("未知解析器时启动必须失败");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("no-such-parser"),
                    "失败信息应点名未知解析器，实际: " + expected.getMessage());
        }
    }

    /**
     * KCP：一问一答轮询回环（KcpServer 同机对端，req/data 主题回 JSON 行）。
     */
    @Test
    void kcpCollectorDeliversRows() throws Exception {
        int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        com.chua.common.support.network.server.ServerSetting setting = new com.chua.common.support.network.server.ServerSetting();
        setting.setPort(port);
        com.chua.kcp.support.server.KcpServer server = new com.chua.kcp.support.server.KcpServer(setting);
        // KCP 服务端主题协议为 topic:payload：客户端 execute 经 req/<topic> 通道下发，
        // 服务端在收到请求后以 resp/<topic>:<reqId>|<body> 经 publish 回应答。
        // 以 SyncServerListener 拦截原始帧：req/data:<reqId>|<req> -> publish resp 回帧。
        server.addListener(new com.chua.common.support.network.server.SyncServerListener() {
            @Override
            public void onMessage(String clientId, String topic, Object payload) {
                // 客户端 execute 发 req/<topic>:<reqId>|<body>，服务端按首个冒号切分：
                // topic=req/data，payload=<reqId>|<body>；回 resp/data:<reqId>|<json>
                if ("req/data".equals(topic)) {
                    String text = payload == null ? "" : String.valueOf(payload).trim();
                    int sep = text.indexOf('|');
                    String reqId = sep >= 0 ? text.substring(0, sep) : "";
                    server.publish("resp/data", reqId + "|{\"id\":7,\"name\":\"kcp-ok\"}");
                }
            }
        });
        server.start();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        KcpActiveCollector collector = new KcpActiveCollector();
        try {
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", port, "topic", "data",
                    "source", "kcp-src", "interval", 500, "timeout", 3000, "clientId", "datalake-kcp-test"));
            collector.registerMapping("kcp-src", "p-kcp");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 1, 15_000);
            } finally {
                collector.stop();
            }
        } finally {
            server.stop();
        }
        assertTrue(delivered.stream().anyMatch(e -> "kcp-ok".equals(e.getParsed().get("name"))),
                "KCP 行应展开 name 字段，实际: " + delivered.stream().map(e -> e.getParsed()).toList());
    }

    /**
     * EIP：封装往返回环（假服务端回注册 + SendRRData 封装帧），默认 eip 解析出头字段。
     */
    @Test
    void eipCollectorDeliversEncapsulationRow() throws Exception {
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread echo = new Thread(() -> serveEip(server), "test-eip-echo");
            echo.setDaemon(true);
            echo.start();
            EipActiveCollector collector = new EipActiveCollector();
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", server.getLocalPort(),
                    "source", "eip-src", "interval", 500, "timeout", 3000));
            collector.registerMapping("eip-src", "p-eip");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 1, 10_000);
            } finally {
                collector.stop();
            }
        }
        Map<String, Object> row = delivered.get(0).getParsed();
        assertEquals(0x006F, ((Number) row.get("command")).intValue(), "响应命令应为 SendRRData");
        assertEquals("SendRRData", row.get("commandName"));
        assertEquals(99L, ((Number) row.get("session")).longValue(), "会话句柄应回读注册值");
    }

    /**
     * SPI 目录应列出默认/脚本主动采集器（含 KCP/EIP），供管理面下拉渲染。
     */
    @Test
    void activeCollectorCatalogContainsDefaults() {
        var names = com.chua.common.support.spi.ServiceProvider.of(ActiveCollector.class).getExtensions();
        for (String expected : List.of("SCRIPT", "TCP", "UDP", "HTTP-ACTIVE", "ENGINE", "KCP", "EIP")) {
            assertTrue(names.contains(expected), "SPI 目录应包含 " + expected + "，实际: " + names);
        }
    }

    private static void serveEip(ServerSocket server) {
        try (Socket socket = server.accept()) {
            java.io.InputStream in = socket.getInputStream();
            java.io.OutputStream out = socket.getOutputStream();
            // 注册帧 -> 回会话 99
            byte[] first = readFrame(in);
            int command = (first[0] & 0xFF) | ((first[1] & 0xFF) << 8);
            if (command == 0x0065) {
                out.write(eipFrame(0x0065, 99, new byte[]{0x01, 0x00, 0x00, 0x00}));
                out.flush();
            }
            // SendRRData -> 回封装帧（CIP 响应服务码 0x8E + 两字节样例值）
            byte[] second = readFrame(in);
            int command2 = (second[0] & 0xFF) | ((second[1] & 0xFF) << 8);
            if (command2 == 0x006F) {
                byte[] cip = new byte[]{(byte) 0x8E, 0x00, 0x2A, 0x00};
                out.write(eipFrame(0x006F, 99, cip));
                out.flush();
            }
        } catch (Exception ignored) {
            // 测试端点单次往返
        }
    }

    private static byte[] readFrame(java.io.InputStream in) throws Exception {
        byte[] header = new byte[24];
        int read = 0;
        while (read < 24) {
            int n = in.read(header, read, 24 - read);
            if (n < 0) {
                throw new IllegalStateException("EIP 测试帧头不完整");
            }
            read += n;
        }
        int length = (header[2] & 0xFF) | ((header[3] & 0xFF) << 8);
        byte[] body = new byte[length];
        read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) {
                throw new IllegalStateException("EIP 测试帧体不完整");
            }
            read += n;
        }
        byte[] all = new byte[24 + length];
        System.arraycopy(header, 0, all, 0, 24);
        System.arraycopy(body, 0, all, 24, length);
        return all;
    }

    private static byte[] eipFrame(int command, long session, byte[] body) {
        byte[] frame = new byte[24 + body.length];
        frame[0] = (byte) (command & 0xFF);
        frame[1] = (byte) ((command >> 8) & 0xFF);
        frame[2] = (byte) (body.length & 0xFF);
        frame[3] = (byte) ((body.length >> 8) & 0xFF);
        frame[4] = (byte) (session & 0xFF);
        frame[5] = (byte) ((session >> 8) & 0xFF);
        frame[6] = (byte) ((session >> 16) & 0xFF);
        frame[7] = (byte) ((session >> 24) & 0xFF);
        System.arraycopy(body, 0, frame, 24, body.length);
        return frame;
    }

    private static void serveTcp(ServerSocket server) {
        try (Socket socket = server.accept()) {
            // 采集器缺省不发请求：服务端直接回两行后关连接，模拟「连上即推数」的设备口径
            OutputStream out = socket.getOutputStream();
            out.write("{\"id\":1,\"name\":\"alpha\"}\nplain-line\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception ignored) {
            // 测试端点：失败只让采集侧失败计数，不打断测试
        }
    }

    private static void serveUdp(java.net.DatagramSocket server) {
        byte[] buffer = new byte[4096];
        java.net.DatagramPacket packet = new java.net.DatagramPacket(buffer, buffer.length);
        try {
            server.receive(packet);
            byte[] reply = "{\"value\":42}".getBytes(StandardCharsets.UTF_8);
            server.send(new java.net.DatagramPacket(reply, reply.length, packet.getAddress(), packet.getPort()));
        } catch (Exception ignored) {
            // 测试端点单次响应
        }
    }

    private static void await(List<DataEnvelope> delivered, int expected, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (delivered.size() >= expected) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("等待投递超时: expected=" + expected + ", actual=" + delivered.size());
    }
}
