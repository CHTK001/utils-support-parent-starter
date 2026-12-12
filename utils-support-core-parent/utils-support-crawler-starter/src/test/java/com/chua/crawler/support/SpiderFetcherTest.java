package com.chua.crawler.support;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.crawler.support.model.SpiderRequest;
import com.chua.crawler.support.model.SpiderResponse;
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
 * {@link SpiderFetcher} 门户测试：三浏览器抓取器对回环页面的真实行为。
 *
 * <p>门户入口 = SPI 按名取 {@code cdp}/{@code jvppeteer}/{@code playwright}
 * 实现后 {@code fetch(SpiderRequest)}；服务端用 JDK {@code HttpServer}
 * 在回环随机端口推含标记的页面。断言：注册表含三名、未知实现回
 * {@code null}、CDP 与 Jvppeteer 在回环上返回 200 且内容含标记；
 * Playwright 构造需驱动浏览器（C 级，本机未预装驱动时 SPI 无参实例化
 * 被吞回 {@code null}，直接构造抛 "Failed to create driver"），按显式
 * 失败口径收口，不断言其回环成功。</p>
 */
class SpiderFetcherTest {

    private HttpServer server;
    private String url;

    @BeforeEach
    void startLoopback() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/page", ex -> {
            byte[] body = "<html><body>spider-probe-marker</body></html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.setExecutor(new java.util.concurrent.ThreadPoolExecutor(
                0, Integer.MAX_VALUE, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>(), r -> {
            Thread thread = new Thread(r, "spider-fetcher-test-worker");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/page";
    }

    @AfterEach
    void stopLoopback() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void browserFetchersAreRegistered() {
        Set<String> names = ServiceProvider.of(SpiderFetcher.class).getExtensions();
        assertTrue(names.contains("CDP"), "注册表必须含 CDP，实际 " + names);
        assertTrue(names.contains("PLAYWRIGHT"), "注册表必须含 PLAYWRIGHT，实际 " + names);
        assertTrue(names.contains("JVPPETEER"), "注册表必须含 JVPPETEER，实际 " + names);
        assertNull(ServiceProvider.of(SpiderFetcher.class).getExtension("no-such-spider-fetcher"),
                "未知实现必须返回 null");
    }

    @Test
    void cdpFetcherRoundTripsLoopbackPage() {
        SpiderFetcher fetcher = ServiceProvider.of(SpiderFetcher.class).getExtension("cdp");
        assertNotNull(fetcher);
        assertEquals(com.chua.cdp.support.spider.CdpFetcher.class, fetcher.getClass());
        SpiderResponse response = fetcher.fetch(SpiderRequest.builder().url(url).build());
        assertNotNull(response);
        assertEquals(200, response.getStatusCode());
        assertTrue(response.isSuccess(), "回环抓取必须成功，error=" + response.getError());
        assertTrue(response.getContent() != null && response.getContent().contains("spider-probe-marker"),
                "内容必须含回环页面标记");
    }

    @Test
    void jvppeteerFetcherRoundTripsLoopbackPage() {
        SpiderFetcher fetcher = ServiceProvider.of(SpiderFetcher.class).getExtension("jvppeteer");
        assertNotNull(fetcher, "带 jvppeteer 运行时依赖时必须能取到实例");
        assertEquals(com.chua.jvppeteer.support.spider.JvppeteerFetcher.class, fetcher.getClass());
        SpiderResponse response = fetcher.fetch(SpiderRequest.builder().url(url).build());
        assertNotNull(response);
        assertEquals(200, response.getStatusCode());
        assertTrue(response.isSuccess(), "回环抓取必须成功，error=" + response.getError());
        assertTrue(response.getContent() != null && response.getContent().contains("spider-probe-marker"),
                "内容必须含回环页面标记");
    }

    @Test
    void playwrightFetcherIsExplicitAboutDriverAvailability() {
        // 有驱动浏览器时实例非空；无驱动时构造显式抛 "Failed to create driver"
        // （探针实测），SPI 无参取用被吞回 null——两种都是显式口径，不断言回环成功。
        try {
            SpiderFetcher fetcher = new com.chua.playwright.support.spider.PlaywrightFetcher();
            assertNotNull(fetcher);
            SpiderResponse response = fetcher.fetch(SpiderRequest.builder().url(url).build());
            assertNotNull(response);
            assertEquals(200, response.getStatusCode());
            assertTrue(response.getContent() != null && response.getContent().contains("spider-probe-marker"),
                    "有驱动时回环内容必须含标记");
        } catch (RuntimeException e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("driver") || hint.contains("Failed to create"),
                    "无驱动时失败信息必须可定位到 driver，实际 " + hint);
        }
    }
}
