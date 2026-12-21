package com.chua.common.support.network.download;

import com.chua.common.support.lang.process.ProgressBar;
import com.chua.common.support.lang.process.ProgressBarBuilder;
import com.chua.common.support.lang.process.ProgressBarStyle;
import com.chua.common.support.network.ip.pool.IpEntry;
import com.chua.common.support.network.ip.pool.IpPool;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内置 HTTP/HTTPS 下载实现。
 *
 * <p>支持：单线程、动态分块并发（工作队列，慢连接只拖尾一个小块）、按源站学习并发连接上限
 * 与渐进爬坡收敛、分块断点续传、单文件续传、限速、进度回调、取消、{@link IpPool} 代理池。</p>
 *
 * <p>并发续传约定：临时数据 {@code <partPrefix><目标文件名>.part}，旁路元数据
 * {@code <partPrefix><目标文件名>.parts} 记录 url / 总大小 / 块大小 / 已完成块区间；
 * url 与总大小一致才复用已有进度，否则丢弃重下。分块完成前不会写出目标文件。</p>
 */
@Slf4j
@Spi("default")
public class DefaultDownloadService implements DownloadService {

    /**
     * 单次读写缓冲大小。
     */
    private static final int DEFAULT_BUFFER_SIZE = 64 * 1024;
    /**
     * 小于 1MB 的文件不分片。
     */
    private static final long MIN_PART_BYTES = 1024 * 1024L;
    /**
     * 在途并发连接上限。
     */
    private static final int MAX_CONCURRENCY = 32;
    /**
     * 未学习到源站上限时的初始连接数（之后按 {@link #RAMP_INTERVAL_MS} 逐步爬坡）。
     */
    private static final int INITIAL_CONNECTIONS = 4;
    /**
     * 连接数爬坡间隔。
     */
    private static final long RAMP_INTERVAL_MS = 50L;
    /**
     * 命中连接上限后的重试退避（等待并发收敛）。
     */
    private static final long LIMIT_RETRY_BACKOFF_MS = 300L;
    /**
     * 按源站学习到的连接上限有效期。
     */
    private static final long HOST_LIMIT_TTL_MS = 24L * 60 * 60 * 1000;
    /**
     * 学习到上限后尝试多 1 条连接的探测周期。
     */
    private static final long HOST_PROBE_INTERVAL_MS = 5L * 60 * 1000;
    /**
     * 动态分块的块大小范围。
     */
    private static final long MIN_BLOCK_BYTES = 256 * 1024L;
    private static final long MAX_BLOCK_BYTES = 1024 * 1024L;
    /**
     * 分块进度元数据落盘节流间隔。
     */
    private static final long STATE_PERSIST_INTERVAL_MS = 200L;
    /**
     * 连续无进展失败的重试次数。
     */
    private static final int MAX_RETRIES = 3;
    /**
     * 单块下载尝试次数上限。
     */
    private static final int MAX_TOTAL_ATTEMPTS = 16;
    /**
     * 重试基础退避毫秒数。
     */
    private static final long RETRY_BACKOFF_MS = 150L;
    /**
     * 默认请求头。
     */
    private static final String DEFAULT_USER_AGENT = "Mozilla/5.0 (compatible; ChuaDownloader/4.0)";

    /**
     * 按源站（scheme + host + port）学习的连接上限。
     */
    private static final ConcurrentHashMap<String, HostLimit> HOST_LIMITS = new ConcurrentHashMap<>();

    @Override
    public DownloadResult execute(DownloadConfig config) throws DownloadException, IOException {
        String filename = DownloadUtils.resolveFilename(config.getUrl(), config.getFilename());
        Path targetDir = config.getTargetDir() != null ? config.getTargetDir() : Path.of(".");
        Path targetFile = targetDir.resolve(filename);
        boolean hasParts = hasPartState(targetFile, config);

        // 直接调用 DownloadService 时也要在 HEAD 之前完成 MD5 命中判断，避免无意义网络请求。
        String precheckedMd5 = null;
        if (!config.isForceDownload() && !config.isSkipMd5Check()
                && StringUtils.isNotBlank(config.getExpectedMd5())
                && Files.isRegularFile(targetFile) && !hasParts) {
            precheckedMd5 = DownloadUtils.computeMd5(targetFile);
            if (config.getExpectedMd5().trim().equalsIgnoreCase(precheckedMd5)) {
                log.info("[DownloadService] 本地文件 MD5 匹配，跳过下载: {}", targetFile);
                return buildResult(targetFile, true, "md5_match", config.getExpectedMd5().trim());
            }
        }

        HeadInfo head = head(config);

        // 1. 本地完整文件检查：只有远端大小明确且本地大小一致才跳过；
        //    部分文件/分片状态必须继续走断点续传。
        if (!config.isForceDownload() && Files.isRegularFile(targetFile) && !hasParts
                && head.length() > 0 && Files.size(targetFile) == head.length()) {
            if (!config.isSkipMd5Check() && StringUtils.isNotBlank(config.getExpectedMd5())) {
                String actualMd5 = precheckedMd5 != null ? precheckedMd5 : DownloadUtils.computeMd5(targetFile);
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

        // 2. 断点续传偏移（目标文件为单线程下载的临时完整文件；分块由 parts 状态管理）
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
        downloadSingle(targetFile, config, resumeOffset, head.length());
        return buildResult(targetFile, false, "downloaded", config.getExpectedMd5());
    }

    // ======================== 单线程下载 ========================

    /**
     * 单线程顺序下载（目标文件本身承担断点续传；失败后按已有文件大小续传重试）。
     */
    private void downloadSingle(Path targetFile, DownloadConfig config, long resumeOffset, long totalSizeHint)
            throws IOException {
        Progress progress = new Progress(config.getProgressListener());
        ProgressBar bar = null;
        int consecutiveFailures = 0;
        int attempts = 0;
        long initialStart = Math.max(0L, resumeOffset);
        boolean firstAttempt = true;
        while (true) {
            long existing = firstAttempt ? initialStart
                    : (Files.isRegularFile(targetFile) ? Files.size(targetFile) : 0L);
            long before = existing;
            OpenedConnection opened = null;
            boolean healthy = false;
            try {
                opened = openConnection(config);
                HttpURLConnection conn = opened.connection();
                try {
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(config.getConnectTimeoutMs());
                    conn.setReadTimeout(config.getReadTimeoutMs());
                    applyHeaders(conn, config);
                    if (existing > 0) {
                        conn.setRequestProperty("Range", "bytes=" + existing + "-");
                    }
                    conn.connect();
                    checkCancelled(config);

                    int responseCode = conn.getResponseCode();
                    boolean isPartial = responseCode == 206;
                    if (responseCode != 200 && !isPartial) {
                        String message = "HTTP " + responseCode + ": " + conn.getResponseMessage();
                        if (isRetryableStatus(responseCode)) {
                            throw new IOException(message);
                        }
                        throw new DownloadException(message);
                    }
                    healthy = true;
                    long contentLength = conn.getContentLengthLong();
                    long startOffset;
                    long totalSize;
                    if (isPartial) {
                        long rangeStart = parseContentRangeStart(conn.getHeaderField("Content-Range"), existing);
                        if (rangeStart != existing) {
                            throw new IOException("服务端 Range 起始位置不符: expected=" + existing + " actual=" + rangeStart);
                        }
                        startOffset = existing;
                        long rangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"));
                        if (rangeTotal > 0) {
                            totalSize = rangeTotal;
                        } else if (contentLength >= 0) {
                            totalSize = startOffset + contentLength;
                        } else {
                            totalSize = totalSizeHint;
                        }
                    } else {
                        startOffset = 0L;
                        totalSize = contentLength >= 0 ? contentLength : totalSizeHint;
                    }

                    if (bar == null && config.isShowProgress() && totalSize > 0) {
                        bar = ProgressBarBuilder.builder()
                                .setTaskName(targetFile.getFileName().toString())
                                .setInitialMax(totalSize)
                                .setStyle(ProgressBarStyle.PYTHON_DOWNLOAD)
                                .showSpeed()
                                .startsFrom(startOffset, Duration.ZERO)
                                .build();
                    }
                    if (bar != null) {
                        bar.stepTo(startOffset);
                    }
                    progress.update(startOffset, totalSize);

                    try (InputStream in = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(targetFile.toFile(), isPartial);
                         FileChannel channel = fos.getChannel()) {
                        InputStream source = config.getMaxSpeed() > 0
                                ? new ThrottledInputStream(in, config.getMaxSpeed()) : in;
                        byte[] buf = new byte[DEFAULT_BUFFER_SIZE];
                        ByteBuffer out = ByteBuffer.wrap(buf);
                        long downloaded = startOffset;
                        int n;
                        while ((n = source.read(buf)) != -1) {
                            checkCancelled(config);
                            out.position(0).limit(n);
                            while (out.hasRemaining()) {
                                channel.write(out);
                            }
                            downloaded += n;
                            progress.update(downloaded, totalSize);
                            if (bar != null) {
                                bar.stepBy(n);
                            }
                        }
                    }

                    long actual = Files.isRegularFile(targetFile) ? Files.size(targetFile) : 0L;
                    if (totalSize > 0 && actual < totalSize) {
                        throw new IOException("下载不完整: expected=" + totalSize + " actual=" + actual);
                    }
                    if (totalSize <= 0) {
                        totalSize = actual;
                    }
                    progress.update(totalSize, totalSize);
                    if (bar != null) {
                        bar.stepTo(totalSize);
                    }
                    log.info("[DownloadService] 下载完成: {} ({} bytes)", targetFile.getFileName(), actual);
                    return;
                } finally {
                    opened.connection().disconnect();
                }
            } catch (DownloadException e) {
                throw e;
            } catch (IOException e) {
                long current = Files.isRegularFile(targetFile) ? Files.size(targetFile) : 0L;
                boolean madeProgress = current > before;
                if (madeProgress) {
                    consecutiveFailures = 0;
                } else {
                    consecutiveFailures++;
                }
                attempts++;
                if (consecutiveFailures > MAX_RETRIES || attempts >= MAX_TOTAL_ATTEMPTS) {
                    throw new DownloadException("下载失败: " + e.getMessage(), e);
                }
                log.warn("[DownloadService] 下载中断，准备续传重试({}/{}): {} (offset={})",
                        attempts, MAX_RETRIES, e.getMessage(), current);
                sleepBackoff(consecutiveFailures, e);
            } finally {
                if (opened != null) {
                    releasePoolEntry(config, opened.poolEntry(), healthy);
                }
                firstAttempt = false;
            }
        }
    }

    // ======================== 动态分块并发下载 ========================

    /**
     * 动态分块并发下载：小粒度块共享队列（工作窃取式负载均衡）+ 源站连接上限学习/爬坡收敛。
     */
    private void downloadWithConcurrency(Path targetFile, DownloadConfig config, HeadInfo head,
                                         long resumeOffset) throws DownloadException {
        ProgressBar totalBar = null;
        Progress progress = new Progress(config.getProgressListener());
        Path dataFile = partDataFile(targetFile, config);
        Path metaFile = partMetaFile(targetFile, config);
        DynamicState state = null;
        try {
            long totalSize = head.length();
            boolean hasParts = hasPartState(targetFile, config);
            if (totalSize <= 0) {
                downloadSingle(targetFile, config, resumeOffset, head.length());
                return;
            }
            if (!head.acceptRanges() && !hasParts) {
                log.warn("[DownloadService] 服务端不支持 Range，降级为单线程下载");
                downloadSingle(targetFile, config, resumeOffset, head.length());
                return;
            }
            int requested = Math.min(Math.max(1, config.getConcurrency()), MAX_CONCURRENCY);
            requested = (int) Math.min(requested, Math.max(1L, totalSize / MIN_PART_BYTES));
            if (requested <= 1) {
                downloadSingle(targetFile, config, resumeOffset, head.length());
                return;
            }

            String hostKey = hostKey(config.getUrl());
            HostLimit learned = lookupHostLimit(hostKey);
            int ceiling = requested;
            boolean hadLearned = learned != null;
            if (hadLearned) {
                long now = System.currentTimeMillis();
                if (now >= learned.nextProbeAt) {
                    ceiling = Math.min(requested, learned.limit + 1);
                    learned.nextProbeAt = now + HOST_PROBE_INTERVAL_MS;
                } else {
                    ceiling = Math.min(requested, learned.limit);
                }
                ceiling = Math.max(1, ceiling);
            }
            int initialConnections = hadLearned ? ceiling : Math.min(ceiling, INITIAL_CONNECTIONS);
            ConnectionLimiter limiter = new ConnectionLimiter(initialConnections, ceiling);

            state = readDynamicState(dataFile, metaFile, config.getUrl(), totalSize);
            if (state == null) {
                deletePartsQuietly(targetFile, config);
                long blockSize = resolveBlockSize(totalSize, requested);
                int totalBlocks = (int) ((totalSize + blockSize - 1) / blockSize);
                state = new DynamicState(dataFile, metaFile, config.getUrl(), totalSize, blockSize, totalBlocks, new BitSet());
                writeDynamicState(state);
            }

            if (config.isShowProgress()) {
                totalBar = ProgressBarBuilder.builder()
                        .setTaskName(targetFile.getFileName().toString())
                        .setInitialMax(totalSize)
                        .setStyle(ProgressBarStyle.PYTHON_DOWNLOAD)
                        .showSpeed()
                        .startsFrom(state.downloaded.get(), Duration.ZERO)
                        .build();
            }
            final ProgressBar finalBar = totalBar;
            final DynamicState dynamicState = state;
            progress.update(state.downloaded.get(), totalSize);

            try (FileChannel channel = FileChannel.open(dataFile,
                    StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                if (channel.size() > totalSize) {
                    channel.truncate(totalSize);
                }
                if (!state.allDone()) {
                    ExecutorService pool = ThreadUtils.newDaemonFixedThreadPool(requested, "prism-download-worker");
                    List<Future<?>> futures = new ArrayList<>(requested);
                    IOException firstError = null;
                    try {
                        for (int i = 0; i < requested; i++) {
                            final int workerId = i;
                            futures.add(pool.submit(() -> {
                                try {
                                    runBlockWorker(workerId, dynamicState, config, limiter, progress, finalBar,
                                            channel, totalSize);
                                    return null;
                                } catch (RangeNotSupportedException e) {
                                    dynamicState.rangeUnsupported.set(true);
                                    throw e;
                                }
                            }));
                        }
                        for (Future<?> future : futures) {
                            try {
                                future.get();
                            } catch (ExecutionException e) {
                                if (firstError == null) {
                                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                                    firstError = cause instanceof IOException io
                                            ? io : new IOException(cause.getMessage(), cause);
                                }
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new DownloadException("并发下载被中断", e);
                    } finally {
                        pool.shutdownNow();
                        awaitTerminationQuietly(pool);
                    }
                    if (state.rangeUnsupported.get()
                            || (firstError instanceof RangeNotSupportedException)) {
                        log.warn("[DownloadService] 源站忽略 Range，回退单线程下载");
                        state = null;
                        deletePartsQuietly(targetFile, config);
                        downloadSingle(targetFile, config, resumeOffset, head.length());
                        return;
                    }
                    if (firstError != null) {
                        throw firstError;
                    }
                    if (!state.allDone()) {
                        throw new IOException("并发下载未完成: done=" + state.doneCount() + "/" + state.totalBlocks);
                    }
                }
            }

            long actual = Files.isRegularFile(dataFile) ? Files.size(dataFile) : 0L;
            if (actual != totalSize) {
                throw new IOException("临时文件大小不符: expected=" + totalSize + " actual=" + actual);
            }
            try {
                Files.move(dataFile, targetFile,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(dataFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
            deleteParts(targetFile, config);
            progress.update(totalSize, totalSize);
            if (totalBar != null) {
                totalBar.stepTo(totalSize);
            }
            // 探测成功则逐步抬高学习到的上限；命中上限时 onLimit 已写入更低值
            if (hadLearned && !limiter.limitHit() && ceiling > learned.limit) {
                recordHostLimitRaised(hostKey, ceiling);
            }
            log.info("[DownloadService] 并发下载完成: {} ({} bytes, {} 线程, 块 {} KB)",
                    targetFile.getFileName(), Files.size(targetFile), requested, state.blockSize / 1024L);
        } catch (DownloadException e) {
            throw e;
        } catch (IOException e) {
            throw new DownloadException("并发下载失败: " + e.getMessage(), e);
        } finally {
            if (state != null && !state.allDone()) {
                state.persistQuietly();
            }
            if (totalBar != null) {
                totalBar.close();
            }
        }
    }

    /**
     * 动态分块 worker：按连接限流器等待可用槽位，从共享块队列领取任务；失败按情况重入队或重试。
     */
    private void runBlockWorker(int workerId, DynamicState state, DownloadConfig config,
                                ConnectionLimiter limiter, Progress progress, ProgressBar totalBar,
                                FileChannel channel, long totalSize) throws IOException {
        while (!state.allDone()) {
            if (state.rangeUnsupported.get()) {
                return;
            }
            try {
                if (!limiter.awaitSlot(workerId, state)) {
                    return;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            int blockIndex = state.claimBlock();
            if (blockIndex < 0) {
                if (state.allDone()) {
                    return;
                }
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            boolean completed;
            try {
                completed = downloadBlock(blockIndex, workerId, state, config, limiter, progress,
                        totalBar, channel);
            } catch (RangeNotSupportedException e) {
                throw e;
            }
            if (!completed) {
                state.requeue(blockIndex);
            }
        }
    }

    /**
     * 下载一个动态块，失败重试/限流收敛/代理池借还均在此闭环。
     */
    private boolean downloadBlock(int blockIndex, int workerId, DynamicState state, DownloadConfig config,
                                  ConnectionLimiter limiter, Progress progress, ProgressBar totalBar,
                                  FileChannel channel) throws IOException {
        long blockStart = (long) blockIndex * state.blockSize;
        long blockLength = state.blockLength(blockIndex);
        long blockEnd = blockStart + blockLength - 1;
        int consecutiveFailures = 0;
        int attempts = 0;
        String hostKey = hostKey(config.getUrl());
        while (true) {
            checkCancelled(config);
            OpenedConnection opened = null;
            boolean healthy = false;
            try {
                opened = openConnection(config);
                HttpURLConnection conn = opened.connection();
                try {
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(config.getConnectTimeoutMs());
                    conn.setReadTimeout(Math.min(config.getReadTimeoutMs(), 60_000));
                    applyHeaders(conn, config);
                    conn.setRequestProperty("Range", "bytes=" + blockStart + "-" + blockEnd);
                    // 分块请求不复用连接：慢连接/限流连接不会被后续块再次选中
                    conn.setRequestProperty("Connection", "close");
                    conn.connect();
                    checkCancelled(config);

                    int responseCode = conn.getResponseCode();
                    if (responseCode == 200) {
                        throw new RangeNotSupportedException("服务端对分块请求返回 200（忽略 Range）");
                    }
                    if (responseCode == 429 || responseCode == 503 || responseCode == 403) {
                        int newTarget = limiter.onLimit(workerId);
                        recordHostLimitLower(hostKey, newTarget);
                        log.warn("[DownloadService] 源站连接受限 HTTP {}，收敛到 {} 连接（源站 {}）",
                                responseCode, newTarget, hostKey);
                        sleepQuietly(LIMIT_RETRY_BACKOFF_MS);
                        attempts++;
                        if (limiter.target() <= workerId) {
                            return false;
                        }
                        if (attempts >= MAX_TOTAL_ATTEMPTS) {
                            throw new IOException("HTTP " + responseCode + " for block " + blockIndex);
                        }
                        continue;
                    }
                    if (responseCode != 206) {
                        String message = "HTTP " + responseCode + " for block " + blockIndex;
                        if (isRetryableStatus(responseCode)) {
                            throw new IOException(message);
                        }
                        throw new DownloadException(message);
                    }
                    healthy = true;
                    try (InputStream in = conn.getInputStream()) {
                        InputStream source = config.getMaxSpeed() > 0
                                ? new ThrottledInputStream(in, config.getMaxSpeed()) : in;
                        byte[] buf = new byte[DEFAULT_BUFFER_SIZE];
                        ByteBuffer out = ByteBuffer.wrap(buf);
                        long written = 0L;
                        int n;
                        while (written < blockLength && (n = source.read(buf)) != -1) {
                            checkCancelled(config);
                            int toWrite = (int) Math.min(n, blockLength - written);
                            out.position(0).limit(toWrite);
                            long pos = blockStart + written;
                            while (out.hasRemaining()) {
                                pos += channel.write(out, pos);
                            }
                            written += toWrite;
                            long shown = Math.min(state.totalSize, state.downloaded.get() + written);
                            progress.update(shown, state.totalSize);
                            if (toWrite < n) {
                                break;
                            }
                        }
                        if (written != blockLength) {
                            throw new IOException("块 " + blockIndex + " 不完整: expected=" + blockLength
                                    + " actual=" + written);
                        }
                    }
                    state.markDone(blockIndex);
                    if (totalBar != null) {
                        totalBar.stepBy(blockLength);
                    }
                    progress.update(state.downloaded.get(), state.totalSize);
                    return true;
                } finally {
                    if (!healthy) {
                        opened.connection().disconnect();
                    }
                }
            } catch (RangeNotSupportedException e) {
                throw e;
            } catch (DownloadException e) {
                throw e;
            } catch (IOException e) {
                consecutiveFailures++;
                attempts++;
                if (consecutiveFailures > MAX_RETRIES || attempts >= MAX_TOTAL_ATTEMPTS) {
                    throw new IOException("块 " + blockIndex + " 下载失败: " + e.getMessage(), e);
                }
                log.warn("[DownloadService] 块 {} 重试({}/{}): {}",
                        blockIndex, attempts, MAX_RETRIES, e.getMessage());
                sleepBackoff(consecutiveFailures, e);
            } finally {
                if (opened != null) {
                    releasePoolEntry(config, opened.poolEntry(), healthy);
                }
            }
        }
    }

    /**
     * 动态分块大小：按总大小/并发推导并限制在 256KB~512KB，64KB 对齐。
     */
    private static long resolveBlockSize(long totalSize, int concurrency) {
        long raw = totalSize / Math.max(1L, concurrency * 16L);
        long size = Math.max(MIN_BLOCK_BYTES, Math.min(MAX_BLOCK_BYTES, raw));
        long align = 64 * 1024L;
        size = ((size + align - 1) / align) * align;
        return Math.max(align, Math.min(totalSize, size));
    }

    // ======================== 动态分块状态 ========================

    /**
     * 动态分块下载状态（含临时文件/元数据与原子进度）。
     */
    private static final class DynamicState {
        private final Path dataFile;
        private final Path metaFile;
        private final String url;
        private final long totalSize;
        private final long blockSize;
        private final int totalBlocks;
        private final BitSet done;
        private final AtomicInteger nextBlock = new AtomicInteger();
        private final ConcurrentLinkedQueue<Integer> retryQueue = new ConcurrentLinkedQueue<>();
        private final AtomicLong downloaded;
        private final AtomicBoolean rangeUnsupported = new AtomicBoolean(false);
        private int doneCount;
        private long lastPersistAt;
        private final Object persistLock = new Object();

        private DynamicState(Path dataFile, Path metaFile, String url, long totalSize,
                             long blockSize, int totalBlocks, BitSet done) {
            this.dataFile = dataFile;
            this.metaFile = metaFile;
            this.url = url;
            this.totalSize = totalSize;
            this.blockSize = blockSize;
            this.totalBlocks = totalBlocks;
            this.done = done;
            long sum = 0L;
            int count = 0;
            for (int i = done.nextSetBit(0); i >= 0 && i < totalBlocks; i = done.nextSetBit(i + 1)) {
                sum += blockLength(i);
                count++;
            }
            this.downloaded = new AtomicLong(sum);
            this.doneCount = count;
            this.lastPersistAt = System.currentTimeMillis();
        }

        private long blockLength(int index) {
            long start = (long) index * blockSize;
            return Math.min(blockSize, totalSize - start);
        }

        private int claimBlock() {
            Integer retry = retryQueue.poll();
            if (retry != null) {
                return retry;
            }
            while (true) {
                int index = nextBlock.getAndIncrement();
                if (index >= totalBlocks) {
                    return -1;
                }
                synchronized (persistLock) {
                    if (!done.get(index)) {
                        return index;
                    }
                }
            }
        }

        private void requeue(int index) {
            retryQueue.add(index);
        }

        private boolean allDone() {
            synchronized (persistLock) {
                return doneCount >= totalBlocks;
            }
        }

        private int doneCount() {
            synchronized (persistLock) {
                return doneCount;
            }
        }

        private void markDone(int index) {
            synchronized (persistLock) {
                if (done.get(index)) {
                    return;
                }
                done.set(index);
                doneCount++;
                downloaded.addAndGet(blockLength(index));
                long now = System.currentTimeMillis();
                if (doneCount < totalBlocks && now - lastPersistAt >= STATE_PERSIST_INTERVAL_MS) {
                    try {
                        writeDynamicStateLocked(this);
                        lastPersistAt = now;
                    } catch (IOException e) {
                        log.warn("[DownloadService] 写入分块进度失败（忽略，继续下载）: {}", e.getMessage());
                    }
                }
            }
        }

        private void persistQuietly() {
            synchronized (persistLock) {
                try {
                    writeDynamicStateLocked(this);
                } catch (IOException e) {
                    log.warn("[DownloadService] 写入分块进度失败（忽略）: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 读取动态分块状态；元数据缺失/旧格式/不匹配返回 null。
     */
    private static DynamicState readDynamicState(Path dataFile, Path metaFile, String url, long totalSize) {
        if (!Files.isRegularFile(metaFile) || !Files.isRegularFile(dataFile)) {
            return null;
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(metaFile)) {
            properties.load(in);
        } catch (Exception e) {
            return null;
        }
        try {
            if (!url.equals(properties.getProperty("url", ""))) {
                return null;
            }
            long total = Long.parseLong(properties.getProperty("total", "0"));
            long blockSize = Long.parseLong(properties.getProperty("blockSize", "0"));
            int blocks = Integer.parseInt(properties.getProperty("blocks", "0"));
            if (total != totalSize || blockSize <= 0 || blocks <= 0) {
                return null;
            }
            int expected = (int) ((totalSize + blockSize - 1) / blockSize);
            if (blocks != expected) {
                return null;
            }
            BitSet done = decodeDone(properties.getProperty("done", ""), blocks);
            return new DynamicState(dataFile, metaFile, url, totalSize, blockSize, blocks, done);
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeDynamicState(DynamicState state) throws IOException {
        synchronized (state.persistLock) {
            writeDynamicStateLocked(state);
        }
    }

    private static void writeDynamicStateLocked(DynamicState state) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("url", state.url);
        properties.setProperty("total", Long.toString(state.totalSize));
        properties.setProperty("blockSize", Long.toString(state.blockSize));
        properties.setProperty("blocks", Integer.toString(state.totalBlocks));
        properties.setProperty("done", encodeDone(state.done, state.totalBlocks));
        Path tmp = state.metaFile.resolveSibling(state.metaFile.getFileName() + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            properties.store(out, "update-provider dynamic segmented download");
        }
        try {
            Files.move(tmp, state.metaFile,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, state.metaFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String encodeDone(BitSet done, int totalBlocks) {
        StringBuilder sb = new StringBuilder();
        int i = done.nextSetBit(0);
        while (i >= 0 && i < totalBlocks) {
            int j = i;
            while (j + 1 < totalBlocks && done.get(j + 1)) {
                j++;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(i);
            if (j > i) {
                sb.append('-').append(j);
            }
            i = done.nextSetBit(j + 1);
        }
        return sb.toString();
    }

    private static BitSet decodeDone(String text, int totalBlocks) {
        BitSet bits = new BitSet(totalBlocks);
        if (StringUtils.isBlank(text)) {
            return bits;
        }
        for (String token : text.split(",")) {
            String value = token.trim();
            if (value.isEmpty()) {
                continue;
            }
            int dash = value.indexOf('-');
            try {
                if (dash > 0) {
                    int from = Math.max(0, Integer.parseInt(value.substring(0, dash).trim()));
                    int to = Math.min(totalBlocks - 1, Integer.parseInt(value.substring(dash + 1).trim()));
                    if (to >= from) {
                        bits.set(from, to + 1);
                    }
                } else {
                    int idx = Integer.parseInt(value);
                    if (idx >= 0 && idx < totalBlocks) {
                        bits.set(idx);
                    }
                }
            } catch (NumberFormatException ignore) {
                // 损坏的区间忽略，未完成块会重新下载
            }
        }
        return bits;
    }

    // ======================== 连接限流与源站上限学习 ========================

    /**
     * 下载内连接数控制器：初始保守连接数逐步爬坡，命中源站上限时收敛并停止爬坡。
     */
    private static final class ConnectionLimiter {
        private int target;
        private int maxAllowed;
        private long nextRampAt;
        private boolean limitHit;

        ConnectionLimiter(int initial, int maxAllowed) {
            this.target = Math.max(1, Math.min(initial, maxAllowed));
            this.maxAllowed = Math.max(1, maxAllowed);
            this.nextRampAt = System.currentTimeMillis() + RAMP_INTERVAL_MS;
        }

        synchronized boolean awaitSlot(int workerId, DynamicState state) throws InterruptedException {
            while (workerId >= target && !state.allDone()) {
                long now = System.currentTimeMillis();
                if (workerId == target && target < maxAllowed && now >= nextRampAt) {
                    target++;
                    nextRampAt = now + RAMP_INTERVAL_MS;
                    notifyAll();
                }
                if (workerId < target) {
                    break;
                }
                wait(50L);
            }
            return !state.allDone() && workerId < target;
        }

        synchronized int onLimit(int workerId) {
            if (workerId < target) {
                target = Math.max(1, target - 1);
                maxAllowed = target;
                limitHit = true;
                nextRampAt = Long.MAX_VALUE;
                notifyAll();
            }
            return target;
        }

        synchronized int target() {
            return target;
        }

        synchronized boolean limitHit() {
            return limitHit;
        }
    }

    /**
     * 源站连接上限学习记录。
     */
    private static final class HostLimit {
        private volatile int limit;
        private volatile long expiresAt;
        private volatile long nextProbeAt;

        HostLimit(int limit, long expiresAt, long nextProbeAt) {
            this.limit = limit;
            this.expiresAt = expiresAt;
            this.nextProbeAt = nextProbeAt;
        }
    }

    private static HostLimit lookupHostLimit(String hostKey) {
        HostLimit item = HOST_LIMITS.get(hostKey);
        if (item == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (item.expiresAt <= now) {
            HOST_LIMITS.remove(hostKey, item);
            return null;
        }
        return item;
    }

    private static void recordHostLimitLower(String hostKey, int limit) {
        if (StringUtils.isBlank(hostKey) || limit <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        HOST_LIMITS.compute(hostKey, (key, old) -> {
            int newLimit = limit;
            if (old != null && old.expiresAt > now && old.limit > 0 && old.limit < limit) {
                newLimit = old.limit;
            }
            return new HostLimit(newLimit, now + HOST_LIMIT_TTL_MS, now + HOST_PROBE_INTERVAL_MS);
        });
    }

    private static void recordHostLimitRaised(String hostKey, int limit) {
        if (StringUtils.isBlank(hostKey) || limit <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        HOST_LIMITS.put(hostKey, new HostLimit(limit, now + HOST_LIMIT_TTL_MS, now + HOST_PROBE_INTERVAL_MS));
    }

    private static String hostKey(String url) {
        try {
            URL parsed = new URL(url);
            int port = parsed.getPort();
            if (port <= 0) {
                port = parsed.getDefaultPort();
            }
            return parsed.getProtocol() + "://" + parsed.getHost() + ":" + port;
        } catch (Exception e) {
            return url;
        }
    }

    // ======================== 分片状态 ========================

    private static Path partDataFile(Path targetFile, DownloadConfig config) {
        String prefix = config.getPartPrefix();
        return targetFile.resolveSibling(prefix + targetFile.getFileName() + ".part");
    }

    private static Path partMetaFile(Path targetFile, DownloadConfig config) {
        String prefix = config.getPartPrefix();
        return targetFile.resolveSibling(prefix + targetFile.getFileName() + ".parts");
    }

    private static boolean hasPartState(Path targetFile, DownloadConfig config) {
        if (Files.isRegularFile(partMetaFile(targetFile, config))) {
            return true;
        }
        if (Files.isRegularFile(partDataFile(targetFile, config))) {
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
     * 删除分片（忽略单个失败）：并发线程退出后仍有句柄未释放时不应让降级单线程一起失败。
     */
    private static void deletePartsQuietly(Path targetFile, DownloadConfig config) {
        String prefix = config.getPartPrefix() + targetFile.getFileName() + ".part";
        Path dir = targetFile.toAbsolutePath().getParent();
        if (dir != null) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path path : stream) {
                    boolean hit = path.getFileName().toString().startsWith(prefix)
                            || path.equals(partMetaFile(targetFile, config));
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

    // ======================== 连接与请求工具 ========================

    private record HeadInfo(long length, boolean acceptRanges) {
    }

    private record OpenedConnection(HttpURLConnection connection, IpEntry poolEntry) {
    }

    private HeadInfo head(DownloadConfig config) {
        OpenedConnection opened = null;
        boolean healthy = false;
        try {
            opened = openConnection(config);
            HttpURLConnection conn = opened.connection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(config.getConnectTimeoutMs());
            conn.setReadTimeout(config.getReadTimeoutMs());
            applyHeaders(conn, config);
            conn.connect();
            int code = conn.getResponseCode();
            long length = conn.getContentLengthLong();
            boolean acceptRanges = "bytes".equalsIgnoreCase(conn.getHeaderField("Accept-Ranges"));
            healthy = code >= 200 && code < 400;
            return new HeadInfo(length, acceptRanges);
        } catch (Exception e) {
            return new HeadInfo(-1, false);
        } finally {
            if (opened != null) {
                opened.connection().disconnect();
                releasePoolEntry(config, opened.poolEntry(), healthy);
            }
        }
    }

    /**
     * 打开连接：显式 proxy 优先；否则从 IpPool 借出一个代理（池空则直连，不阻断）。
     */
    private OpenedConnection openConnection(DownloadConfig config) throws IOException {
        URL url = new URL(config.getUrl());
        if (config.getProxy() != null) {
            return new OpenedConnection((HttpURLConnection) url.openConnection(config.getProxy()), null);
        }
        IpPool pool = config.getIpPool();
        if (pool != null) {
            IpEntry entry = pool.borrow();
            if (entry != null) {
                Proxy proxy = new Proxy(entry.isSocks5() ? Proxy.Type.SOCKS : Proxy.Type.HTTP,
                        new InetSocketAddress(entry.host(), entry.port()));
                return new OpenedConnection((HttpURLConnection) url.openConnection(proxy), entry);
            }
        }
        return new OpenedConnection((HttpURLConnection) url.openConnection(), null);
    }

    private static void releasePoolEntry(DownloadConfig config, IpEntry entry, boolean healthy) {
        if (entry == null || config.getIpPool() == null) {
            return;
        }
        try {
            config.getIpPool().release(entry, healthy);
        } catch (RuntimeException e) {
            log.debug("[DownloadService] 归还 IP 池条目失败: {}", e.getMessage());
        }
    }

    private void applyHeaders(HttpURLConnection conn, DownloadConfig config) {
        // 先给默认头，再让调用方自定义头覆盖（下载二进制不要透明压缩，否则长度/进度都会失真）
        conn.setRequestProperty("Accept-Encoding", "identity");
        conn.setRequestProperty("Accept", "*/*");
        conn.setRequestProperty("User-Agent", DEFAULT_USER_AGENT);
        for (Map.Entry<String, String> entry : config.getHeaders().entrySet()) {
            conn.setRequestProperty(entry.getKey(), entry.getValue());
        }
    }

    private static boolean isRetryableStatus(int responseCode) {
        return responseCode == 408 || responseCode == 429 || (responseCode >= 500 && responseCode <= 599);
    }

    private static long parseContentRangeStart(String contentRange, long fallback) {
        if (StringUtils.isBlank(contentRange)) {
            return fallback;
        }
        String value = contentRange.trim();
        if (value.startsWith("bytes ")) {
            value = value.substring("bytes ".length()).trim();
        }
        int dash = value.indexOf('-');
        if (dash <= 0) {
            return fallback;
        }
        try {
            return Long.parseLong(value.substring(0, dash).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseContentRangeTotal(String contentRange) {
        if (StringUtils.isBlank(contentRange)) {
            return -1L;
        }
        int slash = contentRange.lastIndexOf('/');
        if (slash < 0 || slash == contentRange.length() - 1) {
            return -1L;
        }
        try {
            return Long.parseLong(contentRange.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void sleepBackoff(int consecutiveFailures, IOException cause) throws IOException {
        long delay = Math.min(2_000L, RETRY_BACKOFF_MS * Math.max(1, consecutiveFailures));
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException interrupted = new InterruptedIOException("下载重试等待被中断");
            interrupted.initCause(cause);
            throw interrupted;
        }
    }

    private static void sleepQuietly(long millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException interrupted = new InterruptedIOException("下载等待被中断");
            interrupted.initCause(e);
            throw interrupted;
        }
    }

    private static void awaitTerminationQuietly(ExecutorService pool) {
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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

    /**
     * 源站对分块请求返回 200（忽略 Range）的特殊异常，用于触发单线程降级。
     */
    private static final class RangeNotSupportedException extends IOException {
        RangeNotSupportedException(String message) {
            super(message);
        }
    }

    /** 进度节流：同一百分比 300ms 内不重复回调，避免 SSE/前端被高频帧淹没；100% 必回调。 */
    private static final class Progress {
        private final DownloadProgressListener listener;
        private long lastAt;
        private int lastPct = -1;

        Progress(DownloadProgressListener listener) {
            this.listener = listener;
        }

        void update(long done, long total) {
            if (listener == null || total <= 0) {
                return;
            }
            synchronized (this) {
                int pct = (int) Math.min(100, done * 100 / total);
                long now = System.currentTimeMillis();
                if (done < total && pct == lastPct && now - lastAt < 300) {
                    return;
                }
                lastAt = now;
                lastPct = pct;
                listener.onProgress(done, total);
            }
        }
    }

    // ======================== 限速 InputStream ========================

    /**
     * 令牌桶限速输入流：按纳秒精度补充令牌，避免 1ms 轮询与整数毫秒截断（<1000 B/s 仍生效）。
     */
    private static class ThrottledInputStream extends InputStream {
        private final InputStream delegate;
        private final long bytesPerSecond;
        private double tokens;
        private long lastRefillNanos;

        ThrottledInputStream(InputStream delegate, long bytesPerSecond) {
            this.delegate = delegate;
            this.bytesPerSecond = bytesPerSecond;
            this.tokens = 0;
            this.lastRefillNanos = System.nanoTime();
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b >= 0) {
                throttle(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            int n = delegate.read(b, off, len);
            if (n > 0) {
                throttle(n);
            }
            return n;
        }

        private void throttle(int bytes) throws IOException {
            if (bytesPerSecond <= 0) {
                return;
            }
            long waitNanos;
            synchronized (this) {
                long now = System.nanoTime();
                long elapsed = now - lastRefillNanos;
                if (elapsed > 0) {
                    tokens = Math.min(bytesPerSecond, tokens + elapsed * (double) bytesPerSecond / 1_000_000_000.0);
                    lastRefillNanos = now;
                }
                tokens -= bytes;
                if (tokens >= 0) {
                    return;
                }
                waitNanos = (long) Math.ceil(-tokens * 1_000_000_000.0 / bytesPerSecond);
            }
            try {
                TimeUnit.NANOSECONDS.sleep(waitNanos);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                InterruptedIOException interrupted = new InterruptedIOException("限速等待被中断");
                interrupted.initCause(e);
                throw interrupted;
            }
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
