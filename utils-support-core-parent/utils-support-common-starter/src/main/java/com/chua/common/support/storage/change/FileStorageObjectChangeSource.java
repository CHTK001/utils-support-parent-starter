package com.chua.common.support.storage.change;

import com.chua.common.support.lang.directory.PolledDirectorySupport;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.result.ListObjectResult;
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.utils.StringUtils;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 通过 FileStorage 列表 API 对对象快照做差异比较的通用 ObjectChangeSource。
 *
 * <p>仅用于没有原生事件流的存储或作为低频兜底。它不能发现两个轮询点之间已创建又删除的对象；列表失败时保留旧快照、
 * 发出错误回调并跳过本轮删除推断，避免把暂时性连接故障伪装成全桶删除。</p>
 */
@Spi("file-storage-poll")
public class FileStorageObjectChangeSource implements ObjectChangeSource {

    private static final int PAGE_SIZE = 500;

    private final FileStorage storage;
    private final String source;
    private final String prefix;
    private final long intervalMillis;
    private final boolean ownsStorage;
    private final PolledDirectorySupport support = new PolledDirectorySupport("FileStorageObjectChangeSource");
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ObjectChangeListener listener;
    private volatile DirectoryPollerEnvironment environment;
    private volatile Map<String, ObjectSnapshot> snapshot = Map.of();
    private volatile boolean initialized;
    private volatile Thread worker;

    /**
     * @param storage      已创建的 FileStorage；该对象由调用方拥有，本类关闭时不关闭它
     * @param source       来源标识（通常为 bucket）
     * @param prefix       需要扫描的对象前缀，可空
     * @param intervalMillis 快照间隔，至少 1000ms
     */
    public FileStorageObjectChangeSource(FileStorage storage, String source, String prefix, long intervalMillis) {
        this(storage, source, prefix, intervalMillis, false);
    }

    /**
     * @param storage      存储实例
     * @param source       来源标识
     * @param prefix       对象前缀
     * @param intervalMillis 快照间隔
     * @param ownsStorage  true 时 close() 同时关闭 storage
     */
    public FileStorageObjectChangeSource(FileStorage storage, String source, String prefix,
                                         long intervalMillis, boolean ownsStorage) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.source = source == null ? "" : source;
        this.prefix = prefix == null ? "" : prefix;
        this.intervalMillis = Math.max(1000L, intervalMillis);
        this.ownsStorage = ownsStorage;
    }

    @Override
    public String type() {
        return "file-storage-poll";
    }

    @Override
    public synchronized void start(ObjectChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        if (closed.get()) {
            throw new IllegalStateException("对象变更源已关闭");
        }
        if (!support.markRunning()) {
            return;
        }
        this.listener = listener;
        this.environment = new DirectoryPollerEnvironment(null, intervalMillis,
                java.util.concurrent.TimeUnit.MILLISECONDS);
        // 建立基线后再异步轮询，避免把启动前已经存在的对象报告成 CREATED。
        try {
            pollOnce();
        } catch (RuntimeException e) {
            support.markStopped();
            this.listener = null;
            throw e;
        }
        this.worker = Thread.ofVirtual().name("object-change-poll-" + source).start(this::runLoop);
    }

    @Override
    public boolean isRunning() {
        return support.isRunning();
    }

    /** 主动执行单次扫描，便于宿主调度与门户测试；start() 模式亦调用同一入口。 */
    public synchronized void pollOnce() {
        if (closed.get()) {
            throw new IllegalStateException("对象变更源已关闭");
        }
        try {
            Map<String, ObjectSnapshot> current = readSnapshot();
            Map<String, ObjectSnapshot> previous = snapshot;
            if (initialized) {
                emitDiff(previous, current);
            }
            snapshot = Map.copyOf(current);
            initialized = true;
        } catch (RuntimeException e) {
            ObjectChangeListener target = listener;
            if (target != null) {
                safeError(target, e);
            }
            support.fireError(source, prefix, e);
            throw e;
        }
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        support.markStopped();
        Thread active = worker;
        if (active != null) {
            active.interrupt();
        }
        worker = null;
        listener = null;
        snapshot = Map.of();
        initialized = false;
        if (ownsStorage) {
            try {
                storage.close();
            } catch (Exception e) {
                throw new IllegalStateException("关闭对象存储失败", e);
            }
        }
    }

    private void runLoop() {
        try {
            while (support.isRunning() && !closed.get()) {
                try {
                    Thread.sleep(intervalMillis);
                    pollOnce();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (RuntimeException ignored) {
                    // pollOnce 已上报；保持运行等待下一轮恢复。
                }
            }
        } finally {
            support.markStopped();
        }
    }

    private Map<String, ObjectSnapshot> readSnapshot() {
        Map<String, ObjectSnapshot> objects = new LinkedHashMap<>();
        String marker = null;
        int pages = 0;
        do {
            ListObjectResult result = storage.listObject(ListObjectRequest.builder()
                    .filePath(prefix)
                    .marker(marker)
                    .limit(PAGE_SIZE)
                    .build());
            if (result == null || result.getResultCode() != ObjectResult.ResultCode.SUCCESS) {
                throw new IllegalStateException("列举对象失败: " + (result == null ? "空响应" : result.getMessage()));
            }
            List<Metadata> metadata = result.getMetadata();
            if (metadata != null) {
                for (Metadata item : metadata) {
                    if (item == null || item.isDirectory()) {
                        continue;
                    }
                    String key = item.getKey();
                    if (StringUtils.isNotBlank(key)) {
                        objects.put(key, new ObjectSnapshot(item.getSize(), item.getEtag(), item.getLastModified()));
                    }
                }
            }
            String next = result.getMarker();
            if (StringUtils.isBlank(next)) {
                break;
            }
            if (Objects.equals(marker, next)) {
                throw new IllegalStateException("对象列表分页 marker 未前进: " + next);
            }
            marker = next;
            if (++pages > 1_000_000) {
                throw new IllegalStateException("对象列表页数超过保护上限");
            }
        } while (true);
        return objects;
    }

    private void emitDiff(Map<String, ObjectSnapshot> previous, Map<String, ObjectSnapshot> current) {
        ObjectChangeListener target = listener;
        if (target == null) {
            return;
        }
        Instant now = Instant.now();
        current.forEach((key, value) -> {
            ObjectSnapshot old = previous.get(key);
            if (old == null) {
                fire(target, new ObjectChangeEvent(source, key, ObjectChangeEvent.Operation.CREATED,
                        value.size, value.etag, value.modified(), now));
            } else if (!old.equals(value)) {
                fire(target, new ObjectChangeEvent(source, key, ObjectChangeEvent.Operation.MODIFIED,
                        value.size, value.etag, value.modified(), now));
            }
        });
        previous.forEach((key, old) -> {
            if (!current.containsKey(key)) {
                fire(target, new ObjectChangeEvent(source, key, ObjectChangeEvent.Operation.DELETED,
                        -1, null, null, now));
            }
        });
    }

    private void fire(ObjectChangeListener target, ObjectChangeEvent event) {
        WatcherEvent watcherEvent = switch (event.operation()) {
            case CREATED -> WatcherEvent.CREATE;
            case MODIFIED -> WatcherEvent.MODIFY;
            case DELETED -> WatcherEvent.DELETE;
        };
        if (environment != null && !environment.hasEvent(watcherEvent)) {
            return;
        }
        try {
            target.onChange(event);
        } catch (RuntimeException e) {
            safeError(target, e);
        }
    }

    private static void safeError(ObjectChangeListener target, Throwable error) {
        try {
            target.onError(error);
        } catch (RuntimeException ignored) {
            // 错误回调不得中断对象存储监听线程
        }
    }

    private record ObjectSnapshot(long size, String etag, long lastModified) {
        private Instant modified() {
            return lastModified <= 0 ? null : Instant.ofEpochMilli(lastModified);
        }
    }
}
