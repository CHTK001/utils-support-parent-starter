package com.chua.common.support.lang.benchmark;

import com.chua.common.support.spi.ServiceProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Benchmark} 门户测试：java 引擎对本地 HttpServer 的真实压测与报告。
 *
 * <p>门户入口 = {@link Benchmark#create(String)}（SPI 按名取引擎）；
 * 本批只测 classpath 内可用的 {@code java} 引擎（JDK HttpClient + 虚拟线程），
 * {@code k6} 引擎需外部 k6 二进制、不在断言内，只验其已注册。
 * 目标服务为本机 JDK {@link HttpServer}（真实 HTTP 往返，无 mock），
 * 断言落在「注册表、configure 回显、run 两档行数与总数/成功率、report 文件生成」上。</p>
 */
class BenchmarkTest {

    @Test
    void javaEngineIsRegisteredAndCreates() {
        Set<String> names = ServiceProvider.of(Benchmark.class).getExtensions();
        assertTrue(names.contains("JAVA"), "注册表必须含 JAVA，实际 " + names);
        assertTrue(names.contains("K6"), "注册表必须含 K6（仅注册断言，不在本类真跑），实际 " + names);
        Benchmark benchmark = Benchmark.create("java");
        assertNotNull(benchmark);
        assertEquals("java", benchmark.getType());
        assertNotNull(benchmark.config(), "未 configure 前必须有默认配置而非 null");
        assertNull(Benchmark.create("no-such-engine"), "未知引擎必须返回 null");
    }

    @Test
    void blankTargetAndEmptyLevelsAreRejected() {
        Benchmark benchmark = Benchmark.create("java");
        benchmark.configure(BenchmarkConfig.builder().build());
        assertThrows(IllegalArgumentException.class, benchmark::run,
                "targetUrl 为空必须显式拒绝");
        benchmark.configure(BenchmarkConfig.builder()
                .targetUrl("http://127.0.0.1:1/never").concurrencyLevels(new int[0]).build());
        assertThrows(IllegalArgumentException.class, benchmark::run,
                "concurrencyLevels 显式为空必须拒绝（默认档位是非空的 {100,500,...}）");
    }

    @Test
    void javaEngineRunsAgainstLocalServerAndWritesReport(@TempDir Path dir) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                0, Integer.MAX_VALUE, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>()));
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/echo";
            Path report = dir.resolve("bench.html");
            Benchmark benchmark = Benchmark.create("java");
            BenchmarkConfig config = BenchmarkConfig.builder()
                    .targetUrl(url)
                    .concurrencyLevels(new int[]{4, 8})
                    .iterationsPerVus(2)
                    .reportPath(report.toString())
                    .build();
            assertEquals(benchmark, benchmark.configure(config), "configure 必须返回自身可链式");
            assertEquals(config, benchmark.config());

            BenchmarkResult result = benchmark.run();
            assertNotNull(result);
            assertEquals(2, result.getRows().size(), "两档并发必须各产一行");
            assertEquals(8, result.getRows().get(0).getTotal(), "4 VU × 2 迭代必须共 8 次请求");
            assertEquals(16, result.getRows().get(1).getTotal(), "8 VU × 2 迭代必须共 16 次请求");
            assertEquals(0, result.getRows().stream().mapToLong(r -> r.getFails()).sum(),
                    "本地回环服务零失败");
            assertEquals(100.0, result.getRows().get(0).successRate(), 0.0);
            assertTrue(result.getRows().get(0).getRps() > 0, "RPS 必须为正: " + result.getRows().get(0).getRps());

            File file = benchmark.report();
            assertTrue(file.exists(), "报告文件必须生成: " + file);
            assertTrue(file.length() > 0, "报告不得为空文件");
            assertTrue(Files.readString(file.toPath(), StandardCharsets.UTF_8).contains("Benchmark")
                    || Files.readString(file.toPath(), StandardCharsets.UTF_8).contains("压测"),
                    "报告内容必须含压测字样");
            benchmark.close();
        } finally {
            server.stop(0);
        }
    }
}
