package com.chua.common.support.network.download;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DownloadService} 门户测试：default 实现对本地回环 HTTP 服务的真实下载。
 *
 * <p>门户入口 = SPI 按名取实现（{@code default}）后 {@link DownloadService#execute}；
 * 服务端是本测试内手写的最小 HTTP 服务（ServerSocket，本机回环真实发包），
 * HEAD 显式回 Content-Length（JDK HttpServer 对 HEAD 不回长度，触发不了跳过分支）。
 * 断言落在业务结论上：注册表、真实下载内容、MD5 匹配跳过（md5_match）、
 * 大小匹配但无 MD5 跳过（file_exists）、MD5 不匹配重下、forceDownload 绕过缓存、
 * 未知实现回 null、空白 url 在 builder 期拒绝。</p>
 */
class DownloadServiceTest {

    private static final byte[] PAYLOAD = "hello-download-world".getBytes(StandardCharsets.UTF_8);

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final AtomicInteger getHits = new AtomicInteger();
    private volatile boolean running = true;

    @BeforeEach
    void startServer() throws Exception {
        serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        acceptThread = new Thread(this::serve, "download-test-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    @AfterEach
    void stopServer() throws Exception {
        running = false;
        serverSocket.close();
        if (acceptThread != null) {
            acceptThread.join(2000);
        }
    }

    private void serve() {
        while (running) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (Exception e) {
                return;
            }
            Thread.ofPlatform().start(() -> handle(socket));
        }
    }

    private void handle(Socket socket) {
        try (socket;
             BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             OutputStream out = socket.getOutputStream()) {
            String requestLine = reader.readLine();
            if (requestLine == null) {
                return;
            }
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                // 消费请求头（本测试只用方法判断 HEAD/GET）
            }
            String method = requestLine.split(" ")[0].toUpperCase(Locale.ROOT);
            String head = "HTTP/1.1 200 OK\r\n"
                    + "Content-Length: " + PAYLOAD.length + "\r\n"
                    + "Accept-Ranges: bytes\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            if (!"HEAD".equals(method)) {
                getHits.incrementAndGet();
                out.write(PAYLOAD);
            }
            out.flush();
        } catch (Exception ignored) {
            // 服务端测试连接的正常关闭路径
        }
    }

    private String url() {
        return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/file.txt";
    }

    private DownloadService service() {
        DownloadService service = ServiceProvider.of(DownloadService.class).getExtension("default");
        assertNotNull(service, "default 下载实现必须可 SPI 取出");
        return service;
    }

    private static String md5(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
    }

    @Test
    void defaultImplIsRegisteredAndUnknownReturnsNull() {
        Set<String> names = ServiceProvider.of(DownloadService.class).getExtensions();
        assertTrue(names.contains("DEFAULT"), "注册表必须含 DEFAULT，实际 " + names);
        assertTrue(names.contains("ARIA2"), "注册表必须含 ARIA2，实际 " + names);
        assertEquals(DefaultDownloadService.class, service().getClass());
        assertNull(ServiceProvider.of(DownloadService.class).getExtension("no-such-download"),
                "未知实现必须返回 null");
    }

    @Test
    void downloadsRealPayloadFromLoopbackServer(@TempDir Path dir) throws Exception {
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).showProgress(false).build());
        assertTrue(result.isSuccess(), "下载必须成功");
        assertFalse(result.isSkipped(), "首次下载不得跳过");
        assertEquals("downloaded", result.getReason());
        assertTrue(Files.exists(result.getFile()), "下载文件必须落盘");
        assertEquals("hello-download-world", Files.readString(result.getFile()));
        assertEquals(1, getHits.get(), "服务端必须真实收到 1 次 GET");
    }

    @Test
    void md5MatchSkipsRedownload(@TempDir Path dir) throws Exception {
        DownloadService service = service();
        service.execute(DownloadConfig.builder().url(url()).targetDir(dir).showProgress(false).build());
        int hitsAfterFirst = getHits.get();

        DownloadResult skipped = service.execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).expectedMd5(md5(PAYLOAD)).showProgress(false).build());
        assertTrue(skipped.isSuccess());
        assertTrue(skipped.isSkipped(), "MD5 匹配时必须跳过下载");
        assertEquals("md5_match", skipped.getReason());
        assertEquals(hitsAfterFirst, getHits.get(), "跳过时不得再发 GET 请求");
    }

    @Test
    void sizeMatchWithoutMd5SkipsAsFileExists(@TempDir Path dir) throws Exception {
        DownloadService service = service();
        service.execute(DownloadConfig.builder().url(url()).targetDir(dir).showProgress(false).build());
        int hitsAfterFirst = getHits.get();

        DownloadResult skipped = service.execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).showProgress(false).build());
        assertTrue(skipped.isSuccess());
        assertTrue(skipped.isSkipped(), "大小匹配且未给 MD5 时必须跳过");
        assertEquals("file_exists", skipped.getReason());
        assertEquals(hitsAfterFirst, getHits.get(), "跳过时不得再发 GET 请求");
    }

    @Test
    void md5MismatchRedownloads(@TempDir Path dir) throws Exception {
        DownloadService service = service();
        service.execute(DownloadConfig.builder().url(url()).targetDir(dir).showProgress(false).build());
        int hitsAfterFirst = getHits.get();

        DownloadResult result = service.execute(DownloadConfig.builder()
                .url(url()).targetDir(dir)
                .expectedMd5("00000000000000000000000000000000")
                .showProgress(false).build());
        assertTrue(result.isSuccess());
        assertFalse(result.isSkipped(), "MD5 不匹配必须重新下载");
        assertEquals("downloaded", result.getReason());
        assertTrue(getHits.get() > hitsAfterFirst, "MD5 不匹配时必须真实重发 GET");
        assertEquals("hello-download-world", Files.readString(result.getFile()));
    }

    @Test
    void forceDownloadBypassesCache(@TempDir Path dir) throws Exception {
        DownloadService service = service();
        service.execute(DownloadConfig.builder().url(url()).targetDir(dir).showProgress(false).build());
        int hitsAfterFirst = getHits.get();

        DownloadResult result = service.execute(DownloadConfig.builder()
                .url(url()).targetDir(dir)
                .expectedMd5(md5(PAYLOAD)).forceDownload(true)
                .showProgress(false).build());
        assertTrue(result.isSuccess());
        assertFalse(result.isSkipped(), "forceDownload 必须绕过缓存重下");
        assertTrue(getHits.get() > hitsAfterFirst, "forceDownload 必须真实重发 GET");
    }

    @Test
    void blankUrlRejectedAtBuilder() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DownloadConfig.builder().url(" ").build());
        assertEquals("download url must not be null or blank", ex.getMessage());
        assertThrows(IllegalStateException.class, () -> DownloadConfig.builder().build());
    }
}
