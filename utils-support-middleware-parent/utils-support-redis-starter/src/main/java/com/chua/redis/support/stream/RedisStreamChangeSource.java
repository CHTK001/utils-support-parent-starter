package com.chua.redis.support.stream;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.stream.change.StreamChangeEvent;
import com.chua.common.support.stream.change.StreamChangeListener;
import com.chua.common.support.stream.change.StreamChangeSource;
import com.chua.redis.support.client.RedisUri;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.StreamEntryID;
import redis.clients.jedis.params.XReadGroupParams;
import redis.clients.jedis.params.XReadParams;
import redis.clients.jedis.params.XAutoClaimParams;
import redis.clients.jedis.resps.StreamEntry;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Redis Streams 可靠事件源。
 *
 * <p>无消费组时用 XREAD + stream ID 续读；配置 group/consumer 时用 XREADGROUP，成功回调后 XACK。
 * 消费组会先读取本 consumer 的 PEL，再读取新消息。Redis Streams 保留历史的时长由 MAXLEN/过期策略决定，
 * 本类不擅自延长保留期。未指定初始位点时从当前保留历史最早位置读取。</p>
 */
@Spi("redis-stream")
public class RedisStreamChangeSource implements StreamChangeSource {

    /** 服务端只接受显式的 0-0；StreamEntryID.MINIMUM_ID 序列化成 "-"，XGROUP/XREAD 都会报 Invalid stream ID。 */
    private static final StreamEntryID EARLIEST_ID = new StreamEntryID("0-0");

    private final RedisUri target;
    private final String stream;
    private final String group;
    private final String consumer;
    private final int batchSize;
    private final int blockMillis;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicReference<String> position = new AtomicReference<>();
    private final AtomicReference<String> seed = new AtomicReference<>();
    private volatile Thread worker;
    private volatile StreamChangeListener listener;
    private volatile Jedis activeJedis;

    /** Constructor with sensible blocking defaults. */
    public RedisStreamChangeSource(String uri, String stream, String group, String consumer) {
        this(uri, stream, group, consumer, 100, 1000);
    }

    /** Full constructor. */
    public RedisStreamChangeSource(String uri, String stream, String group, String consumer,
                                   int batchSize, int blockMillis) {
        this.target = RedisUri.of(uri);
        this.stream = require(stream, "stream");
        this.group = blankToNull(group);
        this.consumer = blankToNull(consumer) == null ? "consumer-" + UUID.randomUUID() : consumer;
        this.batchSize = Math.max(1, Math.min(10_000, batchSize));
        // RedisUri uses a 5s socket timeout; keep blocking reads below it.
        this.blockMillis = Math.max(1, Math.min(4_000, blockMillis));
    }

    @Override
    public String type() {
        return "redis-stream";
    }

    @Override
    public synchronized void start(StreamChangeListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("事件监听器不能为空");
        }
        if (running.get()) {
            return;
        }
        this.listener = listener;
        running.set(true);
        worker = Thread.ofVirtual().name("redis-stream-" + stream).start(this::runLoop);
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public String currentPosition() {
        return position.get();
    }

    @Override
    public void seedPosition(String value) {
        if (running.get()) {
            throw new IllegalStateException("消费已启动，不能修改 Redis Streams 位点");
        }
        if (value != null && !value.isBlank()) {
            validatePosition(value);
            seed.set(value);
        } else {
            seed.set(null);
        }
    }

    @Override
    public synchronized void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        Thread thread = worker;
        worker = null;
        if (thread != null) {
            thread.interrupt();
        }
        Jedis jedis = activeJedis;
        activeJedis = null;
        if (jedis != null) {
            jedis.close();
        }
        listener = null;
    }

    private void runLoop() {
        Jedis jedis = null;
        try {
            jedis = target.connect();
            if (!running.get()) {
                return;
            }
            activeJedis = jedis;
            if (!running.get()) {
                activeJedis = null;
                return;
            }
            if (group != null) {
                ensureGroup(jedis);
                consumeGroup(jedis);
            } else {
                consumePlain(jedis);
            }
        } catch (Throwable error) {
            if (running.get()) {
                notifyError(error);
            }
        } finally {
            if (jedis != null) {
                if (activeJedis == jedis) {
                    activeJedis = null;
                }
                jedis.close();
            }
            running.set(false);
        }
    }

    private void ensureGroup(Jedis jedis) {
        try {
            String initial = seed.get();
            // XGROUP CREATE 不接受 "-"（StreamEntryID.MINIMUM_ID 的线上形态），必须用 0-0 表示从头开始。
            jedis.xgroupCreate(stream, group,
                    initial == null ? EARLIEST_ID : new StreamEntryID(initial), true);
        } catch (RuntimeException error) {
            if (!String.valueOf(error.getMessage()).toUpperCase().contains("BUSYGROUP")) {
                throw error;
            }
        }
    }

    private void consumeGroup(Jedis jedis) {
        StreamEntryID claimCursor = StreamEntryID.MINIMUM_ID;
        while (running.get()) {
            Map.Entry<StreamEntryID, List<StreamEntry>> claimed = jedis.xautoclaim(
                    stream, group, consumer, 30_000, claimCursor, XAutoClaimParams.xAutoClaimParams().count(batchSize));
            if (claimed != null && !claimed.getValue().isEmpty()) {
                for (StreamEntry entry : claimed.getValue()) {
                    if (deliver(entry)) {
                        if (jedis.xack(stream, group, entry.getID()) > 0) {
                            position.set(entry.getID().toString());
                        }
                    }
                }
                claimCursor = claimed.getKey();
                continue;
            }
            claimCursor = claimed == null ? StreamEntryID.MINIMUM_ID : claimed.getKey();
            if (claimCursor != null && claimCursor.compareTo(StreamEntryID.MINIMUM_ID) != 0) {
                continue;
            }
            XReadGroupParams params = XReadGroupParams.xReadGroupParams().count(batchSize).block(blockMillis);
            Map<String, List<StreamEntry>> result = jedis.xreadGroupAsMap(group, consumer, params,
                    Map.of(stream, StreamEntryID.XREADGROUP_UNDELIVERED_ENTRY));
            if (result == null || result.isEmpty()) {
                continue;
            }
            for (StreamEntry entry : result.getOrDefault(stream, List.of())) {
                    if (deliver(entry)) {
                    if (jedis.xack(stream, group, entry.getID()) > 0) {
                        position.set(entry.getID().toString());
                    }
                }
            }
        }
    }

    private void consumePlain(Jedis jedis) {
        String initial = position.get();
        if (initial == null) {
            initial = seed.get();
        }
        StreamEntryID cursor = initial == null
                ? EARLIEST_ID : new StreamEntryID(initial);
        while (running.get()) {
            XReadParams params = XReadParams.xReadParams().count(batchSize).block(blockMillis);
            Map<String, List<StreamEntry>> result = jedis.xreadAsMap(params, Map.of(stream, cursor));
            if (result == null || result.isEmpty()) {
                continue;
            }
            for (StreamEntry entry : result.getOrDefault(stream, List.of())) {
                if (deliver(entry)) {
                    cursor = entry.getID();
                    position.set(cursor.toString());
                } else if (running.get()) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private boolean deliver(StreamEntry entry) {
        StreamChangeListener targetListener = listener;
        if (targetListener == null) {
            return false;
        }
        try {
            targetListener.onChange(new StreamChangeEvent(stream, entry.getID().toString(),
                    entry.getFields(), Instant.now()));
            return true;
        } catch (Exception error) {
            notifyError(error);
            return false;
        }
    }

    private void notifyError(Throwable error) {
        StreamChangeListener targetListener = listener;
        if (targetListener != null) {
            try {
                targetListener.onError(error);
            } catch (RuntimeException ignored) {
                // error callback cannot terminate the consumer loop
            }
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static void validatePosition(String value) {
        if (!value.matches("\\d+-\\d+")) {
            throw new IllegalArgumentException("Redis Streams 位点必须是 <毫秒>-<序号> 格式");
        }
        new StreamEntryID(value);
    }
}
