package com.chua.common.support.network.download;

import com.chua.common.support.network.accelerate.AbstractPrefixAccelerator;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Downloader} 接入加速门户的单元测试。
 *
 * <p>用本地 {@link HttpServer} 自证网络：断言请求确实被改写到加速节点路径、
 * 节点失败时按候选链回落到原始地址、非支持域名不被改写、全部失败时抛异常。
 * 不访问外网。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DownloaderTest {

    /**
     * 下载内容
     */
    private static final byte[] PAYLOAD = "accelerate-payload".getBytes(StandardCharsets.UTF_8);

    /**
     * 实际到达本地服务的请求路径
     */
    private final List<String> requestedPaths = new CopyOnWriteArrayList<>();

    /**
     * 本地下载服务
     */
    private HttpServer server;

    /**
     * 服务基础地址
     */
    private String base;

    @TempDir
    Path workDir;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        System.clearProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + "custom.base");
        requestedPaths.clear();
    }

    @Test
    void requestsGoThroughConfiguredNode() throws Exception {
        System.setProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + "custom.base", base + "/mirror");

        String url = base + "/file.bin";
        DownloadResult result = Downloader.create()
                .url(url)
                .filename("file.bin")
                .target(workDir)
                .showProgress(false)
                .accelerate("custom")
                .execute();

        assertTrue(result.isSuccess());
        assertFalse(requestedPaths.isEmpty(), "应至少发出 HEAD/GET 请求");
        for (String path : requestedPaths) {
            assertTrue(path.startsWith("/mirror/"), "请求应经加速节点: " + requestedPaths);
            assertTrue(path.endsWith("/file.bin"), "加速地址应携带原始地址: " + path);
        }
        assertArrayEquals(PAYLOAD, Files.readAllBytes(workDir.resolve("file.bin")));
    }

    @Test
    void fallsBackToOriginalUrlWhenNodeFails() throws Exception {
        System.setProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + "custom.base",
                "http://127.0.0.1:" + freePort() + "/");

        DownloadResult result = Downloader.create()
                .url(base + "/file.bin")
                .filename("file.bin")
                .target(workDir)
                .showProgress(false)
                .accelerate("custom")
                .execute();

        assertTrue(result.isSuccess(), "节点不可用时应回落到原始地址");
        assertFalse(requestedPaths.isEmpty());
        for (String path : requestedPaths) {
            assertEquals("/file.bin", path, "回落请求不应再带节点前缀: " + requestedPaths);
        }
        assertArrayEquals(PAYLOAD, Files.readAllBytes(workDir.resolve("file.bin")));
    }

    @Test
    void unsupportedHostIsNotRewritten() throws Exception {
        DownloadResult result = Downloader.create()
                .url(base + "/file.bin")
                .filename("file.bin")
                .target(workDir)
                .showProgress(false)
                .accelerate("gh-proxy")
                .execute();

        assertTrue(result.isSuccess());
        assertEquals(List.of("/file.bin"), List.copyOf(requestedPaths).stream()
                .distinct().toList(), "非 GitHub 地址不应被改写");
    }

    @Test
    void withoutAccelerateOriginalUrlIsUsed() throws Exception {
        DownloadResult result = Downloader.create()
                .url(base + "/file.bin")
                .filename("file.bin")
                .target(workDir)
                .showProgress(false)
                .execute();

        assertTrue(result.isSuccess());
        assertTrue(requestedPaths.stream().allMatch("/file.bin"::equals), "未配置加速时直接请求原始地址");
    }

    @Test
    void throwsWhenEveryCandidateFails() throws Exception {
        int deadPort = freePort();
        System.setProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + "custom.base",
                "http://127.0.0.1:" + deadPort + "/");

        Downloader downloader = Downloader.create()
                .url("http://127.0.0.1:" + deadPort + "/file.bin")
                .filename("file.bin")
                .target(workDir)
                .showProgress(false)
                .connectTimeout(500)
                .readTimeout(500)
                .accelerate("custom");

        assertThrows(IOException.class, downloader::execute);
        assertTrue(requestedPaths.isEmpty());
        assertFalse(Files.exists(workDir.resolve("file.bin")));
    }

    @Test
    void accelerateWithoutNameFallsBackToPortalDefault() throws Exception {
        // 非 GitHub 地址在默认节点（gh-proxy）下不改写，请求仍直达本地服务
        DownloadResult result = Downloader.create()
                .url(base + "/file.bin")
                .filename("file.bin")
                .target(workDir)
                .showProgress(false)
                .accelerate()
                .execute();

        assertNotNull(result);
        assertTrue(result.isSuccess());
        assertTrue(requestedPaths.stream().allMatch("/file.bin"::equals));
    }

    @Test
    void md5CacheHitSkipsHeadAndDownloadService(@TempDir Path dir) throws Exception {
        String url = base + "/file.bin";
        DownloadResult first = Downloader.create()
                .url(url)
                .filename("file.bin")
                .target(dir)
                .showProgress(false)
                .execute();
        assertTrue(first.isSuccess());
        int requestsAfterFirstDownload = requestedPaths.size();

        DownloadResult cached = Downloader.create()
                .url(url)
                .filename("file.bin")
                .target(dir)
                .expectedMd5(md5(PAYLOAD))
                .showProgress(false)
                .execute();

        assertTrue(cached.isSuccess());
        assertTrue(cached.isSkipped(), "本地 MD5 命中时应直接返回缓存结果");
        assertEquals("md5_match", cached.getReason());
        assertEquals(requestsAfterFirstDownload, requestedPaths.size(),
                "MD5 命中不得再发 HEAD/GET，也不得进入 DownloadService");
    }

    @Test
    void md5MismatchCallsDownloadServiceAndReplacesLocalFile(@TempDir Path dir) throws Exception {
        String url = base + "/file.bin";
        Downloader.create()
                .url(url)
                .filename("file.bin")
                .target(dir)
                .showProgress(false)
                .execute();
        int requestsAfterFirstDownload = requestedPaths.size();

        DownloadResult result = Downloader.create()
                .url(url)
                .filename("file.bin")
                .target(dir)
                .expectedMd5("00000000000000000000000000000000")
                .showProgress(false)
                .execute();

        assertTrue(result.isSuccess());
        assertFalse(result.isSkipped(), "MD5 不匹配时不得返回缓存结果");
        assertTrue(requestedPaths.size() > requestsAfterFirstDownload,
                "MD5 不匹配时必须进入真实下载服务");
        assertArrayEquals(PAYLOAD, Files.readAllBytes(dir.resolve("file.bin")));
    }

    /**
     * 本地下载服务：HEAD 返回无体响应，GET 返回固定内容。
     *
     * @param exchange 请求
     * @throws IOException IO 异常
     */
    private void handle(HttpExchange exchange) throws IOException {
        requestedPaths.add(exchange.getRequestURI().getPath());
        exchange.getResponseHeaders().add("Accept-Ranges", "bytes");
        if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(200, PAYLOAD.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(PAYLOAD);
        }
    }

    /**
     * 取一个当前空闲端口（随后关闭，用于构造不可用节点）。
     *
     * @return 端口号
     * @throws IOException IO 异常
     */
    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String md5(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
    }
}
