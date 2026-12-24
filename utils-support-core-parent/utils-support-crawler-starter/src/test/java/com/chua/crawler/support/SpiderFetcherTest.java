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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpiderFetcher} 门户测试：三浏览器抓取器对回环页面的真实行为。
 *
 * <p>本模块只提供抓取契约，浏览器实现由 cdp/jvppeteer/playwright 三个
 * 可选 starter 提供。这里仅断言 SPI 目录与未知名字，不静态引用可选实现，
 * 各实现的真实页面行为由对应 starter 的门户测试负责。</p>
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
    void browserFetcherDirectoryIsAvailable() {
        Set<String> names = ServiceProvider.of(SpiderFetcher.class).getExtensions();
        assertNull(ServiceProvider.of(SpiderFetcher.class).getExtension("no-such-spider-fetcher"),
                "未知实现必须返回 null");
        assertTrue(names.contains("HTTP"), "基础 crawler 必须注册 HTTP，实际 " + names);
        assertTrue(names.contains("BROWSER"), "基础 crawler 必须注册 BROWSER 门面，实际 " + names);
        assertTrue(names.contains("AUTO"), "基础 crawler 必须注册 AUTO，实际 " + names);
    }
}
