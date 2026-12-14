package com.chua.datalake.support.collector;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.script.ScriptProvider;
import com.chua.datalake.support.model.DataEnvelope;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 脚本解析模式门户测试（TCP 行解析 + 脚本解析器）。
 *
 * <p>真实回环：纯脚本模式经 {@code ScriptFlow} 跑脚本文件、
 * bean 模式经 {@code ScriptMarker} 把源码造一次实例，均配真实 TCP 假端点逐行投递，
 * 断言业务行内容（脚本归一字段），不 mock 脚本引擎与标记器。
 * 引擎未装配时按既有口径跳过并标未实测（与 {@code ActiveCollectorTest} 同守门）。</p>
 *
 * @author CH
 */
class ScriptParserPortalTest {

    /**
     * 纯脚本模式：脚本把每行文本包成 {@code {"value": 原文, "src": 来源}} 投递。
     */
    @Test
    void tcpWithScriptParserDeliversRows(@TempDir Path dir) throws Exception {
        assumeGroovyAvailable();
        Path script = dir.resolve("row-parser.groovy");
        Files.writeString(script, """
                def out = []
                for (Object o : lines) {
                    String line = String.valueOf(o)
                    if (line.isBlank()) continue
                    out.add([value: line, src: 'scripted'])
                }
                return out
                """, StandardCharsets.UTF_8);
        try (ServerSocket server = new ServerSocket(0)) {
            Thread echo = new Thread(() -> serveTcp(server), "test-script-parser");
            echo.setDaemon(true);
            echo.start();
            List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
            TcpActiveCollector collector = new TcpActiveCollector();
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", server.getLocalPort(),
                    "source", "tcp-script-src",
                    "parserScript", script.toString(),
                    "parserEngine", "groovy",
                    "parserMode", "script",
                    "interval", 300));
            collector.registerMapping("tcp-script-src", "p-tcp-script");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 2, 15_000);
            } catch (AssertionError timeout) {
                throw new AssertionError(timeout.getMessage() + "，status=" + collector.getStatus(), timeout);
            } finally {
                collector.stop();
            }
            assertTrue(delivered.stream().allMatch(e -> "scripted".equals(e.getParsed().get("src"))),
                    "脚本归一字段应透出，实际: " + delivered.stream().map(e -> e.getParsed()).toList());
            assertEquals("script", collector.getStatus().get("parser"));
        }
    }

    /**
     * bean 模式：Groovy 脚本类经 ScriptMarker 造一次实例，自带 parse 方法认入参表。
     */
    @Test
    void tcpWithBeanParserDeliversRows() throws Exception {
        assumeGroovyAvailable();
        String beanSource = """
                class BeanParser {
                    List parse(Map input) {
                        return (input.lines ?: []).collect { line -> [value: line, via: 'bean'] }
                    }
                }
                """;
        try (ServerSocket server = new ServerSocket(0)) {
            Thread echo = new Thread(() -> serveTcp(server), "test-bean-parser");
            echo.setDaemon(true);
            echo.start();
            List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
            TcpActiveCollector collector = new TcpActiveCollector();
            collector.configure(Map.of(
                    "host", "127.0.0.1", "port", server.getLocalPort(),
                    "source", "tcp-bean-src",
                    "parserScript", beanSource,
                    "parserEngine", "groovy",
                    "parserMode", "bean",
                    "interval", 300));
            collector.registerMapping("tcp-bean-src", "p-tcp-bean");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            try {
                await(delivered, 2, 15_000);
            } catch (AssertionError timeout) {
                throw new AssertionError(timeout.getMessage() + "，status=" + collector.getStatus(), timeout);
            } finally {
                collector.stop();
            }
            assertTrue(delivered.stream().allMatch(e -> "bean".equals(e.getParsed().get("via"))),
                    "bean collect 归一字段应透出，实际: " + delivered.stream().map(e -> e.getParsed()).toList());
        }
    }

    private static void assumeGroovyAvailable() {
        Set<String> engines = ServiceProvider.of(ScriptProvider.class).getExtensions();
        Assumptions.assumeTrue(engines.stream().anyMatch(n -> n.equalsIgnoreCase("groovy")),
                "groovy 脚本引擎未装配（注册表 " + engines + "），本类跳过并标未实测");
    }

    private static void serveTcp(ServerSocket server) {
        // 每连必回两行后关连接（采集器短连接逐轮新建，与被测口径一致）
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                OutputStream out = socket.getOutputStream();
                out.write("{\"id\":1,\"name\":\"alpha\"}\nplain-line\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (Exception ignored) {
                return;
            }
        }
    }

    private static void await(List<DataEnvelope> delivered, int expected, long timeoutMillis)
            throws InterruptedException {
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
