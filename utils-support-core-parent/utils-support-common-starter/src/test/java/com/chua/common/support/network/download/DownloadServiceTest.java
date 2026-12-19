package com.chua.common.support.network.download;

import com.chua.common.support.network.ip.pool.IpEntry;
import com.chua.common.support.network.ip.pool.IpPool;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
 * 未知实现回 null、空白 url 在 builder 期拒绝；并发分片真的超过 4 连接、
 * 单线程/分片中断后按已有字节续传重试不整包重下、低速限速与默认请求头。</p>
 */
class DownloadServiceTest {

    private static final byte[] PAYLOAD = "hello-download-world".getBytes(StandardCharsets.UTF_8);
    private static final int BUFFER = 64 * 1024;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final AtomicInteger getHits = new AtomicInteger();
    private final AtomicInteger activeGets = new AtomicInteger();
    private final AtomicInteger maxActiveGets = new AtomicInteger();
    private final AtomicLong bytesSent = new AtomicLong();
    private final List<Map<String, String>> requestHeaders = new CopyOnWriteArrayList<>();
    private final List<Long> rangeStarts = new CopyOnWriteArrayList<>();
    private volatile byte[] payload = PAYLOAD;
    private volatile CountDownLatch concurrencyGate;
    private volatile long failFirstGetAfter = -1;
    private final AtomicBoolean failFirstGetUsed = new AtomicBoolean();
    private volatile long failFirstRangeGetAfter = -1;
    private final AtomicBoolean failFirstRangeGetUsed = new AtomicBoolean();
    private volatile boolean ignoreRange = false;
    private volatile int maxConcurrentGets = 0;
    private final AtomicInteger limit503 = new AtomicInteger();
    private volatile long holdGetMillis = 0L;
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
            Map<String, String> headers = new HashMap<>();
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                int idx = header.indexOf(':');
                if (idx > 0) {
                    headers.put(header.substring(0, idx).trim().toLowerCase(Locale.ROOT),
                            header.substring(idx + 1).trim());
                }
            }
            requestHeaders.add(headers);
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.ROOT) : "GET";
            byte[] body = payload;
            long rangeStart = 0;
            long rangeEnd = body.length - 1L;
            boolean partial = false;
            String rangeHeader = headers.get("range");
            if (rangeHeader != null && rangeHeader.startsWith("bytes=") && !ignoreRange) {
                String spec = rangeHeader.substring("bytes=".length());
                int dash = spec.indexOf('-');
                rangeStart = Long.parseLong(spec.substring(0, dash));
                String endPart = spec.substring(dash + 1);
                if (!endPart.isEmpty()) {
                    rangeEnd = Math.min(body.length - 1L, Long.parseLong(endPart));
                }
                if (rangeStart < 0 || rangeStart > rangeEnd || rangeStart >= body.length) {
                    out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    return;
                }
                partial = true;
                rangeStarts.add(rangeStart);
            } else if ("GET".equals(method)) {
                rangeStarts.add(-1L);
            }
            long length = rangeEnd - rangeStart + 1;
            if ("HEAD".equals(method)) {
                String head = "HTTP/1.1 200 OK\r\n"
                        + "Content-Length: " + body.length + "\r\n"
                        + "Accept-Ranges: bytes\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            getHits.incrementAndGet();
            int active = activeGets.incrementAndGet();
            if (maxConcurrentGets > 0 && active > maxConcurrentGets) {
                activeGets.decrementAndGet();
                limit503.incrementAndGet();
                out.write(("HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            maxActiveGets.accumulateAndGet(active, Math::max);
            if (holdGetMillis > 0) {
                try {
                    Thread.sleep(holdGetMillis);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            CountDownLatch gate = concurrencyGate;
            if (gate != null) {
                gate.countDown();
                try {
                    gate.await(1, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            try {
                String head = (partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n")
                        + "Content-Length: " + length + "\r\n"
                        + "Accept-Ranges: bytes\r\n"
                        + (partial ? "Content-Range: bytes " + rangeStart + "-" + rangeEnd + "/" + body.length + "\r\n" : "")
                        + "Connection: close\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                long limit = length;
                if (failFirstGetAfter >= 0 && "GET".equals(method)
                        && failFirstGetUsed.compareAndSet(false, true)) {
                    limit = Math.min(length, failFirstGetAfter);
                }
                if (failFirstRangeGetAfter >= 0 && partial
                        && failFirstRangeGetUsed.compareAndSet(false, true)) {
                    limit = Math.min(length, failFirstRangeGetAfter);
                }
                long written = 0;
                int offset = (int) rangeStart;
                while (written < limit) {
                    int n = (int) Math.min(BUFFER, limit - written);
                    n = Math.min(n, body.length - offset);
                    if (n <= 0) {
                        break;
                    }
                    out.write(body, offset, n);
                    offset += n;
                    written += n;
                    bytesSent.addAndGet(n);
                }
                out.flush();
            } finally {
                activeGets.decrementAndGet();
            }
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

    private static byte[] pattern(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        return data;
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

    @Test
    void concurrentDownloadUsesConfiguredWorkersBeyondFour(@TempDir Path dir) throws Exception {
        byte[] data = pattern(8 * 1024 * 1024);
        payload = data;
        concurrencyGate = new CountDownLatch(5);
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).concurrency(8).showProgress(false).build());
        assertTrue(result.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(result.getFile()));
        assertTrue(maxActiveGets.get() >= 5,
                "并发分片应超过旧的 4 线程硬上限，实际最大并发=" + maxActiveGets.get());
        try (var files = Files.list(dir)) {
            List<String> leftovers = files.map(p -> p.getFileName().toString())
                    .filter(name -> name.contains(".part")).toList();
            assertTrue(leftovers.isEmpty(), "合并后必须清理全部分片，残留=" + leftovers);
        }
    }

    @Test
    void singleDownloadRetriesFromPartialFileWithoutFullRestart(@TempDir Path dir) throws Exception {
        byte[] data = pattern(2 * 1024 * 1024);
        payload = data;
        failFirstGetAfter = 512 * 1024;
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).concurrency(1).showProgress(false).build());
        assertTrue(result.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(result.getFile()));
        assertTrue(getHits.get() >= 2, "连接中断后应发起续传重试，实际 GET=" + getHits.get());
        assertTrue(rangeStarts.stream().anyMatch(start -> start > 0),
                "重试应携带非零 Range 续传，实际 rangeStarts=" + rangeStarts);
    }

    @Test
    void failedChunkRetriesWithoutRestartingWholeDownload(@TempDir Path dir) throws Exception {
        byte[] data = pattern(4 * 1024 * 1024);
        payload = data;
        failFirstRangeGetAfter = 64 * 1024;
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).concurrency(4).showProgress(false).build());
        assertTrue(result.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(result.getFile()));
        assertTrue(getHits.get() >= 5, "失败块应只重试该块，实际 GET=" + getHits.get());
        assertTrue(bytesSent.get() <= data.length + 2L * 256 * 1024,
                "失败块应从已有字节续传而不是整包重下，实际发送=" + bytesSent.get());
        try (var files = Files.list(dir)) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().contains(".part")),
                    "成功后必须清理分片文件");
        }
    }

    @Test
    void fallsBackToSingleWhenServerClaimsRangeButIgnoresIt(@TempDir Path dir) throws Exception {
        byte[] data = pattern(2 * 1024 * 1024);
        payload = data;
        ignoreRange = true;
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).concurrency(2).showProgress(false).build());
        assertTrue(result.isSuccess(), "源站宣称 Range 实际忽略时应降级单线程成功");
        assertArrayEquals(data, Files.readAllBytes(result.getFile()));
        try (var files = Files.list(dir)) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().contains(".part")),
                    "降级单线程后必须清理分片文件");
        }
    }

    @Test
    void speedLimitAppliesBelowOneKilobytePerSecond(@TempDir Path dir) throws Exception {
        byte[] data = pattern(400);
        payload = data;
        long start = System.nanoTime();
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).maxSpeed(400).showProgress(false).build());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(result.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(result.getFile()));
        assertTrue(elapsedMs >= 700,
                "400 B/s 限速 400 字节应至少等待约 1s，实际 " + elapsedMs + "ms");
    }

    @Test
    void learnsServerConnectionLimitAcrossDownloads(@TempDir Path dir) throws Exception {
        byte[] data = pattern(4 * 1024 * 1024);
        payload = data;
        maxConcurrentGets = 2;
        holdGetMillis = 200L;
        Path firstDir = dir.resolve("first");
        DownloadResult first = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(firstDir).concurrency(8).showProgress(false).build());
        assertTrue(first.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(first.getFile()));
        int firstRejects = limit503.get();
        assertTrue(firstRejects >= 1, "首轮应对源站拒绝做连接收敛，实际 503=" + firstRejects);

        Path secondDir = dir.resolve("second");
        DownloadResult second = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(secondDir).concurrency(8).showProgress(false).build());
        assertTrue(second.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(second.getFile()));
        assertEquals(firstRejects, limit503.get(), "同源站第二轮应复用已学习上限，不再触发新 503");
    }

    @Test
    void dynamicBlockDownloadResumesAfterCancel(@TempDir Path dir) throws Exception {
        byte[] data = pattern(2 * 1024 * 1024);
        payload = data;
        AtomicLong seen = new AtomicLong();
        DownloadConfig interrupted = DownloadConfig.builder()
                .url(url()).targetDir(dir).concurrency(4).showProgress(false)
                .progressListener((done, total) -> seen.set(done))
                .cancelCheck(() -> seen.get() >= 512 * 1024L)
                .build();
        assertThrows(DownloadException.class, () -> service().execute(interrupted));
        try (var files = Files.list(dir)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().contains(".part")),
                    "取消后应保留分块临时文件与进度以便续传");
        }
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).concurrency(4).showProgress(false).build());
        assertTrue(result.isSuccess());
        assertArrayEquals(data, Files.readAllBytes(result.getFile()));
        try (var files = Files.list(dir)) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().contains(".part")),
                    "续传完成后必须清理分块文件");
        }
    }

    @Test
    void usesIpPoolProxyAndEvictsDeadEntry(@TempDir Path dir) throws Exception {
        byte[] data = pattern(64 * 1024);
        int deadPort;
        try (ServerSocket dead = new ServerSocket(0)) {
            deadPort = dead.getLocalPort();
        }
        try (TestProxy proxy = new TestProxy(data)) {
            IpPool pool = new IpPool(List.of(
                    IpEntry.of("127.0.0.1", deadPort),
                    IpEntry.of("127.0.0.1", proxy.port())));
            try {
                DownloadResult result = Downloader.create()
                        .url("http://127.0.0.1:1/file.txt")
                        .filename("file.txt")
                        .target(dir)
                        .showProgress(false)
                        .ipPool(pool)
                        .execute();
                assertTrue(result.isSuccess());
                assertArrayEquals(data, Files.readAllBytes(result.getFile()));
                assertTrue(proxy.requests().stream()
                                .anyMatch(line -> line.startsWith("GET http://127.0.0.1:1/file.txt")),
                        "请求应经 IpPool 代理发出，实际=" + proxy.requests());
            } finally {
                pool.close();
            }
        }
    }

    @Test
    void sendsIdentityEncodingAndHonoursCustomHeaders(@TempDir Path dir) throws Exception {
        DownloadResult result = service().execute(DownloadConfig.builder()
                .url(url()).targetDir(dir).showProgress(false)
                .headers(Map.of("X-Bench", "1", "User-Agent", "CustomUA/1.0"))
                .build());
        assertTrue(result.isSuccess());
        assertFalse(requestHeaders.isEmpty());
        Map<String, String> last = requestHeaders.get(requestHeaders.size() - 1);
        assertEquals("identity", last.get("accept-encoding"), "默认应声明不透明压缩");
        assertEquals("1", last.get("x-bench"), "自定义头必须透传");
        assertEquals("CustomUA/1.0", last.get("user-agent"), "自定义 UA 必须覆盖默认 UA");
    }

    /**
     * 最小 HTTP 代理：不转发上游，直接用固定内容应答，用于证明请求确实经过 IpPool 代理。
     */
    private static final class TestProxy implements AutoCloseable {
        private final ServerSocket socket;
        private final Thread thread;
        private final byte[] body;
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private volatile boolean running = true;

        TestProxy(byte[] body) throws IOException {
            this.body = body;
            this.socket = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
            this.thread = new Thread(this::serve, "download-test-proxy");
            this.thread.setDaemon(true);
            this.thread.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        List<String> requests() {
            return requests;
        }

        private void serve() {
            while (running) {
                try {
                    Socket client = socket.accept();
                    Thread.ofPlatform().start(() -> handle(client));
                } catch (Exception e) {
                    return;
                }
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
                requests.add(requestLine);
                Map<String, String> headers = new HashMap<>();
                String header;
                while ((header = reader.readLine()) != null && !header.isEmpty()) {
                    int idx = header.indexOf(':');
                    if (idx > 0) {
                        headers.put(header.substring(0, idx).trim().toLowerCase(Locale.ROOT),
                                header.substring(idx + 1).trim());
                    }
                }
                String method = requestLine.split(" ")[0].toUpperCase(Locale.ROOT);
                long start = 0;
                long end = body.length - 1L;
                boolean partial = false;
                String range = headers.get("range");
                if (range != null && range.startsWith("bytes=")) {
                    String spec = range.substring("bytes=".length());
                    int dash = spec.indexOf('-');
                    start = Long.parseLong(spec.substring(0, dash));
                    String endPart = spec.substring(dash + 1);
                    if (!endPart.isEmpty()) {
                        end = Math.min(body.length - 1L, Long.parseLong(endPart));
                    }
                    partial = true;
                }
                long length = end - start + 1;
                String head = (partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n")
                        + "Content-Length: " + length + "\r\n"
                        + "Accept-Ranges: bytes\r\n"
                        + (partial ? "Content-Range: bytes " + start + "-" + end + "/" + body.length + "\r\n" : "")
                        + "Connection: close\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                if (!"HEAD".equals(method)) {
                    out.write(body, (int) start, (int) length);
                }
                out.flush();
            } catch (Exception ignored) {
                // 代理测试连接关闭
            }
        }

        @Override
        public void close() throws Exception {
            running = false;
            socket.close();
            thread.join(1000);
        }
    }
}
