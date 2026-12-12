package com.chua.common.support.network.download;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.process.ProgressBar;
import com.chua.common.support.lang.process.ProgressBarBuilder;
import com.chua.common.support.lang.process.ProgressBarStyle;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内置 HTTP/HTTPS 下载实现。
 *
 * <p>支持：单线程、并发分片、断点续传（单文件与分片）、限速、进度回调、取消。</p>
 *
 * <p>分片续传约定：分片文件为 {@code <partPrefix><目标文件名>.part<index>}，
 * 旁路元数据 {@code <partPrefix><目标文件名>.parts} 记录 url / 总大小 / 分片数；
 * 三者一致才复用已有分片，否则丢弃重下。分片完成前不会写出目标文件，
 * 服务重启后再次下载同一 URL 即可从已有分片继续。</p>
 */
@Slf4j
@Spi("default")
public class DefaultDownloadService implements DownloadService {

    private static final int DEFAULT_BUFFER_SIZE = 8192;
    /** 分片最小字节数：小于 1MB 的文件不分片。 */
    private static final long MIN_PART_BYTES = 1024 * 1024L;

    @Override
    public DownloadResult execute(DownloadConfig config) throws DownloadException, IOException {
        String filename = DownloadUtils.resolveFilename(config.getUrl(), config.getFilename());
        Path targetDir = config.getTargetDir() != null ? config.getTargetDir() : Path.of(".");
        Path targetFile = targetDir.resolve(filename);
        HeadInfo head = head(config);
        boolean hasParts = hasPartState(targetFile, config);

        // 1. 本地完整文件检查：只有远端大小明确且本地大小一致才跳过；
        //    部分文件/分片状态必须继续走断点续传。
        if (!config.isForceDownload() && Files.isRegularFile(targetFile) && !hasParts
                && head.length() > 0 && Files.size(targetFile) == head.length()) {
            if (!config.isSkipMd5Check() && StringUtils.isNotBlank(config.getExpectedMd5())) {
                String actualMd5 = DownloadUtils.computeMd5(targetFile);
                if (config.getExpectedMd5().equalsIgnoreCase(actualMd5)) {
                    log.info("[DownloadService] MD5 匹配，跳过下载: {} ({})", filename, actualMd5);
                    return buildResult(targetFile, true, "md5_match", config.getExpectedMd5());
                }
                log.info("[DownloadService] MD5 不匹配: expected={} actual={}，重新下载", config.getExpectedMd5(), actualMd5);
            } else {
                log.info("[DownloadService] 文件已完整（大小匹配），跳过: {}", targetFile);
                return buildResult(targetFile, true, "file_exists", config.getExpectedMd5());
            }
        }

        // 2. 断点续传偏移（目标文件为单线程下载的临时完整文件；分片由 parts 状态管理）
        long existingSize = Files.isRegularFile(targetFile) ? Files.size(targetFile) : 0;
        boolean canResume = head.acceptRanges() || head.length() <= 0;
        long resumeOffset = (canResume && existingSize > 0 && (head.length() <= 0 || existingSize < head.length()))
                ? existingSize : 0;

        Files.createDirectories(targetDir);
        if (config.getConcurrency() > 1 && (hasParts || resumeOffset == 0)) {
            downloadWithConcurrency(targetFile, config, head, resumeOffset);
            return buildResult(targetFile, false, "downloaded", config.getExpectedMd5());
        }
        if (resumeOffset > 0) {
            log.info("[DownloadService] 断点续传: offset={} bytes", resumeOffset);
        }
        downloadSingle(targetFile, config, resumeOffset);
        return buildResult(targetFile, false, "downloaded", config.getExpectedMd5());
    }

    // ======================== 单线程下载 ========================

    /**
     * 单线程顺序下载（目标文件本身承担断点续传）。
     */
    private void downloadSingle(Path targetFile, DownloadConfig config, long resumeOffset) throws IOException {
        ProgressBar bar = null;
        try {
            HttpURLConnection conn = openConnection(config);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(config.getConnectTimeoutMs());
            conn.setReadTimeout(config.getReadTimeoutMs());
            applyHeaders(conn, config);

            if (resumeOffset > 0) {
                conn.setRequestProperty("Range", "bytes=" + resumeOffset + "-");
            }
            conn.connect();
            checkCancelled(config);

            int responseCode = conn.getResponseCode();
            boolean isPartial = (responseCode == 206);
            if (responseCode != 200 && !isPartial) {
                conn.disconnect();
                throw new DownloadException("HTTP " + responseCode + ": " + conn.getResponseMessage());
            }
            long contentLength = conn.getContentLengthLong();
            long totalSize = isPartial ? resumeOffset + contentLength : contentLength;
            long startOffset = isPartial ? resumeOffset : 0;

            if (config.isShowProgress() && totalSize > 0) {
                bar = ProgressBarBuilder.builder()
                        .setTaskName(targetFile.getFileName().toString())
                        .setInitialMax(totalSize)
                        .setStyle(ProgressBarStyle.PYTHON_DOWNLOAD)
                        .showSpeed()
                        .startsFrom(startOffset, Duration.ZERO)
                        .build();
            }
            Progress progress = new Progress(config.getProgressListener());
            progress.update(startOffset, totalSize);

            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(targetFile.toFile(), isPartial);
                 FileChannel channel = fos.getChannel()) {
                ThrottledInputStream throttled = new ThrottledInputStream(in, config.getMaxSpeed());
                ReadableByteChannel rbc = Channels.newChannel(throttled);
                ByteBuffer buf = ByteBuffer.allocate(DEFAULT_BUFFER_SIZE);
                long downloaded = startOffset;
                int n;
                while ((n = rbc.read(buf)) != -1) {
                    checkCancelled(config);
                    buf.flip();
                    channel.write(buf);
                    buf.clear();
                    downloaded += n;
                    progress.update(downloaded, totalSize);
                    if (bar != null) {
                        bar.stepBy(n);
                    }
                }
            } finally {
                conn.disconnect();
                if (bar != null) {
                    bar.close();
                }
            }
            log.info("[DownloadService] 下载完成: {} ({} bytes)", targetFile.getFileName(), Files.size(targetFile));
        } catch (DownloadException e) {
            throw e;
        } catch (IOException e) {
            throw new DownloadException("下载失败: " + e.getMessage(), e);
        }
    }

    // ======================== 并发分片下载 ========================

    /**
     * 并发分片下载：按固定范围切分，分片文件可跨进程/重启续传，全部完成后合并。
     */
    private void downloadWithConcurrency(Path targetFile, DownloadConfig config, HeadInfo head,
                                         long resumeOffset) throws DownloadException {
        try {
            long totalSize = head.length();
            if (totalSize <= 0) {
                downloadSingle(targetFile, config, resumeOffset);
                return;
            }
            if (!head.acceptRanges() && !hasPartState(targetFile, config)) {
                log.warn("[DownloadService] 服务端不支持 Range，降级为单线程下载");
                downloadSingle(targetFile, config, resumeOffset);
                return;
            }
            int concurrency = config.getConcurrency();
            concurrency = (int) Math.min(concurrency, Math.max(1, totalSize / MIN_PART_BYTES));
            if (concurrency <= 1) {
                downloadSingle(targetFile, config, resumeOffset);
                return;
            }

            // 分片元数据必须与本次 url/总大小/分片数一致，否则丢弃旧分片重下
            PartState state = readPartState(targetFile, config);
            if (state == null || state.total() != totalSize || state.concurrency() != concurrency
                    || !state.url().equals(config.getUrl())) {
                deleteParts(targetFile, config);
                writePartState(targetFile, config, totalSize, concurrency);
            }

            long chunkSize = totalSize / concurrency;
            long[] starts = new long[concurrency];
            long[] ends = new long[concurrency];
            for (int i = 0; i < concurrency; i++) {
                starts[i] = i * chunkSize;
                ends[i] = (i == concurrency - 1) ? totalSize - 1 : (starts[i] + chunkSize - 1);
            }

            AtomicLong downloaded = new AtomicLong();
            for (int i = 0; i < concurrency; i++) {
                Path part = partFile(targetFile, config, i);
                long expected = ends[i] - starts[i] + 1;
                if (Files.isRegularFile(part)) {
                    long size = Files.size(part);
                    if (size > expected) {
                        Files.delete(part);
                    } else {
                        downloaded.addAndGet(size);
                    }
                }
            }
            Progress progress = new Progress(config.getProgressListener());
            progress.update(downloaded.get(), totalSize);

            ProgressBar totalBar = null;
            if (config.isShowProgress()) {
                totalBar = ProgressBarBuilder.builder()
                        .setTaskName(targetFile.getFileName().toString())
                        .setInitialMax(totalSize)
                        .setStyle(ProgressBarStyle.PYTHON_DOWNLOAD)
                        .showSpeed()
                        .startsFrom(downloaded.get(), Duration.ZERO)
                        .build();
            }
            ProgressBar finalBar = totalBar;
            // 分片数按用户配置（默认 6），但同时在途连接上限 4，避免部分源站按 IP 限制连接数导致分片挂死。
            ExecutorService pool = ThreadUtils.newFixedThreadPool(Math.min(concurrency, 4));
            var futures = Wraps.<Future<?>>list();
            try {
                for (int i = 0; i < concurrency; i++) {
                    long start = starts[i];
                    long end = ends[i];
                    int partIndex = i;
                    futures.add(pool.submit(() -> {
                        downloadChunk(targetFile, start, end, partIndex,
                                config, downloaded, totalSize, progress, finalBar);
                        return null;
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DownloadException("并发下载被中断", e);
            } finally {
                pool.shutdownNow();
                if (finalBar != null) {
                    finalBar.close();
                }
            }

            mergeParts(targetFile, config, concurrency, starts, ends);
            deleteParts(targetFile, config);
            progress.update(totalSize, totalSize);
            log.info("[DownloadService] 并发下载完成: {} ({} bytes, {} threads)",
                    targetFile.getFileName(), Files.size(targetFile), concurrency);
        } catch (DownloadException e) {
            throw e;
        } catch (ExecutionException e) {
            // 单个分片失败/超时：放弃分片，回退单线程重下，避免任务长时间挂在部分分片上。
            String cause = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
            log.warn("[DownloadService] 并发分片失败，回退单线程: {}", cause);
            try {
                deletePartsQuietly(targetFile, config);
                downloadSingle(targetFile, config, resumeOffset);
            } catch (IOException ioe) {
                throw new DownloadException("并发下载失败（" + cause + "），单线程回退也失败: " + ioe.getMessage(), ioe);
            }
        } catch (IOException e) {
            throw new DownloadException("并发下载失败: " + e.getMessage(), e);
        }
    }

    /**
     * 下载单个分片；已有分片按大小续传剩余 Range。
     */
    private void downloadChunk(Path targetFile, long start, long end, int partIndex,
                               DownloadConfig config, AtomicLong downloaded, long totalSize,
                               Progress progress, ProgressBar totalBar) throws IOException {
        Path part = partFile(targetFile, config, partIndex);
        long expected = end - start + 1;
        long existing = Files.isRegularFile(part) ? Files.size(part) : 0;
        if (existing >= expected) {
            return;
        }
        long from = start + existing;
        HttpURLConnection conn = openConnection(config);
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(config.getConnectTimeoutMs());
            // 分片连接不要用整包下载的 10 分钟读超时，否则源站限流时会长时间挂住
            conn.setReadTimeout(Math.min(config.getReadTimeoutMs(), 60_000));
            applyHeaders(conn, config);
            conn.setRequestProperty("Range", "bytes=" + from + "-" + end);
            conn.connect();
            checkCancelled(config);

            int responseCode = conn.getResponseCode();
            if (responseCode != 206) {
                throw new IOException("HTTP " + responseCode + " for chunk " + partIndex);
            }
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(part.toFile(), existing > 0)) {
                ThrottledInputStream throttled = new ThrottledInputStream(in, config.getMaxSpeed());
                byte[] buf = new byte[DEFAULT_BUFFER_SIZE];
                int n;
                while ((n = throttled.read(buf)) != -1) {
                    checkCancelled(config);
                    fos.write(buf, 0, n);
                    long done = downloaded.addAndGet(n);
                    progress.update(done, totalSize);
                    if (totalBar != null) {
                        totalBar.stepBy(n);
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    /**
     * 合并分片；分片缺失或长度不符时保留分片以便续传。
     */
    private void mergeParts(Path targetFile, DownloadConfig config, int partCount,
                            long[] starts, long[] ends) throws IOException {
        for (int i = 0; i < partCount; i++) {
            Path part = partFile(targetFile, config, i);
            long expected = ends[i] - starts[i] + 1;
            if (!Files.isRegularFile(part) || Files.size(part) != expected) {
                throw new IOException("分片 " + i + " 未完成，保留分片以便续传");
            }
        }
        try (FileOutputStream fos = new FileOutputStream(targetFile.toFile());
             FileChannel out = fos.getChannel()) {
            for (int i = 0; i < partCount; i++) {
                Path part = partFile(targetFile, config, i);
                try (FileChannel in = FileChannel.open(part, StandardOpenOption.READ)) {
                    long offset = 0;
                    long size = in.size();
                    while (offset < size) {
                        offset += in.transferTo(offset, size - offset, out);
                    }
                }
            }
        }
    }

    // ======================== 分片状态 ========================

    private record PartState(String url, long total, int concurrency) {
    }

    private static Path partFile(Path targetFile, DownloadConfig config, int index) {
        String prefix = config.getPartPrefix();
        return targetFile.resolveSibling(prefix + targetFile.getFileName() + ".part" + index);
    }

    private static Path partMetaFile(Path targetFile, DownloadConfig config) {
        String prefix = config.getPartPrefix();
        return targetFile.resolveSibling(prefix + targetFile.getFileName() + ".parts");
    }

    private static PartState readPartState(Path targetFile, DownloadConfig config) {
        Path meta = partMetaFile(targetFile, config);
        if (!Files.isRegularFile(meta)) {
            return null;
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(meta)) {
            properties.load(in);
            return new PartState(properties.getProperty("url", ""),
                    Long.parseLong(properties.getProperty("total", "0")),
                    Integer.parseInt(properties.getProperty("concurrency", "0")));
        } catch (Exception e) {
            return null;
        }
    }

    private static void writePartState(Path targetFile, DownloadConfig config, long total, int concurrency)
            throws IOException {
        Properties properties = new Properties();
        properties.setProperty("url", config.getUrl());
        properties.setProperty("total", Long.toString(total));
        properties.setProperty("concurrency", Integer.toString(concurrency));
        Path meta = partMetaFile(targetFile, config);
        try (var out = Files.newOutputStream(meta)) {
            properties.store(out, "update-provider segmented download");
        }
    }

    private static boolean hasPartState(Path targetFile, DownloadConfig config) {
        if (Files.isRegularFile(partMetaFile(targetFile, config))) {
            return true;
        }
        String prefix = config.getPartPrefix() + targetFile.getFileName() + ".part";
        Path dir = targetFile.toAbsolutePath().getParent();
        if (dir == null) {
            return false;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path path : stream) {
                if (path.getFileName().toString().startsWith(prefix)) {
                    return true;
                }
            }
        } catch (IOException ignore) {
            // 目录不可读时按无分片处理
        }
        return false;
    }

    private static void deleteParts(Path targetFile, DownloadConfig config) throws IOException {
        String prefix = config.getPartPrefix() + targetFile.getFileName() + ".part";
        Path dir = targetFile.toAbsolutePath().getParent();
        if (dir != null) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path path : stream) {
                    if (path.getFileName().toString().startsWith(prefix) || path.equals(partMetaFile(targetFile, config))) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
        Files.deleteIfExists(partMetaFile(targetFile, config));
    }

    /**
     * 删除分片（忽略单个失败）：分片线程的 {@code FileOutputStream} 可能还没关完，
     * 某个分片删不掉时不应把回退单线程下载一并杀掉。
     *
     * @param targetFile 目标文件
     * @param config     下载配置
     */
    private static void deletePartsQuietly(Path targetFile, DownloadConfig config) {
        String prefix = config.getPartPrefix() + targetFile.getFileName() + ".part";
        Path dir = targetFile.toAbsolutePath().getParent();
        if (dir != null) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path path : stream) {
                    boolean hit = path.getFileName().toString().startsWith(prefix) || path.equals(partMetaFile(targetFile, config));
                    if (!hit) {
                        continue;
                    }
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException e) {
                        log.debug("[DownloadService] 删除分片失败（忽略，继续回退）: {} ({})", path, e.getMessage());
                    }
                }
            } catch (IOException e) {
                log.debug("[DownloadService] 清理分片残留失败（忽略，继续回退）: {}", e.getMessage());
            }
        }
        try {
            Files.deleteIfExists(partMetaFile(targetFile, config));
        } catch (IOException e) {
            log.debug("[DownloadService] 删除分片元数据失败（忽略，继续回退）: {}", e.getMessage());
        }
    }

    // ======================== 工具方法 ========================

    private record HeadInfo(long length, boolean acceptRanges) {
    }

    private HeadInfo head(DownloadConfig config) {
        try {
            HttpURLConnection conn = openConnection(config);
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(config.getConnectTimeoutMs());
            conn.setReadTimeout(config.getReadTimeoutMs());
            applyHeaders(conn, config);
            conn.connect();
            long length = conn.getContentLengthLong();
            boolean acceptRanges = "bytes".equalsIgnoreCase(conn.getHeaderField("Accept-Ranges"));
            conn.disconnect();
            return new HeadInfo(length, acceptRanges);
        } catch (Exception e) {
            return new HeadInfo(-1, false);
        }
    }

    private HttpURLConnection openConnection(DownloadConfig config) throws IOException {
        URL url = new URL(config.getUrl());
        if (config.getProxy() != null) {
            return (HttpURLConnection) url.openConnection(config.getProxy());
        }
        return (HttpURLConnection) url.openConnection();
    }

    private void applyHeaders(HttpURLConnection conn, DownloadConfig config) {
        for (java.util.Map.Entry<String, String> entry : config.getHeaders().entrySet()) {
            conn.setRequestProperty(entry.getKey(), entry.getValue());
        }
    }

    private static void checkCancelled(DownloadConfig config) throws DownloadException {
        if (config.getCancelCheck() != null && config.getCancelCheck().getAsBoolean()) {
            throw new DownloadException("下载已取消");
        }
    }

    private static DownloadResult buildResult(Path file, boolean skipped, String reason, String md5) {
        return DownloadResult.builder()
                .success(true)
                .file(file)
                .skipped(skipped)
                .reason(reason)
                .md5(md5)
                .build();
    }

    /** 进度节流：同一百分比 300ms 内不重复回调，避免 SSE/前端被高频帧淹没。 */
    private static final class Progress {
        private final DownloadProgressListener listener;
        private long lastAt;
        private int lastPct = -1;

        Progress(DownloadProgressListener listener) {
            this.listener = listener;
        }

        synchronized void update(long done, long total) {
            if (listener == null || total <= 0) {
                return;
            }
            int pct = (int) Math.min(100, done * 100 / total);
            long now = System.currentTimeMillis();
            if (pct == lastPct && now - lastAt < 300) {
                return;
            }
            lastAt = now;
            lastPct = pct;
            listener.onProgress(done, total);
        }
    }

    // ======================== 限速 InputStream ========================

    private static class ThrottledInputStream extends InputStream {
        private final InputStream delegate;
        private final long bytesPerMs;
        private long tokens;
        private long lastRefill;

        ThrottledInputStream(InputStream delegate, long bytesPerSecond) {
            this.delegate = delegate;
            this.bytesPerMs = bytesPerSecond / 1000;
            this.tokens = bytesPerSecond;
            this.lastRefill = System.currentTimeMillis();
        }

        @Override
        public int read() throws IOException {
            throttle(1);
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            throttle(len);
            return delegate.read(b, off, len);
        }

        private void throttle(int bytes) {
            if (bytesPerMs <= 0) {
                return;
            }
            long now = System.currentTimeMillis();
            long elapsed = now - lastRefill;
            tokens = Math.min(tokens + elapsed * bytesPerMs, bytesPerMs * 1000);
            lastRefill = now;
            while (tokens < bytes) {
                ThreadUtils.sleep(1);
                now = System.currentTimeMillis();
                elapsed = now - lastRefill;
                tokens = Math.min(tokens + elapsed * bytesPerMs, bytesPerMs * 1000);
                lastRefill = now;
            }
            tokens -= bytes;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
