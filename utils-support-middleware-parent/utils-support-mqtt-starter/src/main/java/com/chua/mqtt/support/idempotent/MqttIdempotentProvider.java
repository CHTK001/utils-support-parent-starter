package com.chua.mqtt.support.idempotent;

import com.chua.common.support.task.idempotent.IdempotentProvider;
import com.chua.mqtt.support.client.MqttClientWrapper;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 基于 MQTT retained 消息的幂等提供者：幂等状态即 topic 的保留消息。
 *
 * <p>抢占语义：订阅 topic 读取 retained 值——无保留消息或已过期 → retained 发布
 * {@code PROCESSING|<expiresAt>} 即抢占成功；保留值为未过期状态 → 重复/处理中返回 false。
 * {@code complete} 同 topic 再发 retained {@code DONE|...}；{@code release} 发空 retained 清除；
 * {@code isProcessed} 读保留值判 DONE。</p>
 *
 * <p><b>原子性边界（重要）</b>：MQTT 协议无 CAS 原语，retained 读是「订阅后等保留消息送达」
 * 的异步过程，两连接同时对同一新键抢占仍可能双双读到「无保留」而各自发布。
 * 本实现以进程内键锁串行化「读判 + 发布」窗口，单实例内严格；跨实例不保证只一者成功，
 * 不冒充原子 CAS（与 KvEngine 契约的 {@code supportsCompareAndSet} 同一诚实口径）。
 * 跨实例严格幂等请选 {@code kv}/{@code lock} 模式。</p>
 *
 * <p>topic 映射：业务键中的 {@code / + #} 会被替换为 {@code _}（MQTT topic 层级与通配符
 * 不能进主题名），映射后不同业务键可能碰撞，碰撞概率由调用方键形态决定；
 * 需要精确隔离时请在业务键外层加场景前缀并避免上述字符。</p>
 *
 * <p>构造需已连接的 {@link MqttClientWrapper}；无参构造用默认 broker 新建并启动，
 * broker 不可达时首次调用抛 {@code IllegalStateException} 显式失败，不静默降级。</p>
 */
@Slf4j
public class MqttIdempotentProvider implements IdempotentProvider {

    private static final String PROCESSING = "PROCESSING";
    private static final String DONE = "DONE";
    private static final String PREFIX = "idempotent/";
    /** 等待 retained 消息送达的上限（毫秒）；订阅后 broker 应立即回送保留消息。 */
    private static final long RETAINED_WAIT_MS = 3_000L;

    private final MqttClientWrapper client;
    private final boolean ownsClient;
    private final ConcurrentHashMap<String, Object> keyLocks = new ConcurrentHashMap<>();
    /** 已订阅过的 topic（避免重复订阅；订阅一次后 retained 值经 handler 持续刷新）。 */
    private final ConcurrentHashMap<String, String> retainedCache = new ConcurrentHashMap<>();

    /**
     * 无参构造：只组装默认客户端不连接（供 SPI 按名取用，取用永不因 broker 不可达失败；
     * 首次使用时懒连接，连不上在使用点显式抛 {@code IllegalStateException}）。
     * 默认 broker 可经系统属性 {@code kit.mqtt.broker} 覆盖。
     */
    public MqttIdempotentProvider() {
        this(MqttClientWrapper.builder()
                .broker(System.getProperty("kit.mqtt.broker", "tcp://127.0.0.1:1883"))
                .clientId("mqtt-idempotent-" + System.nanoTime())
                .build(), true);
    }

    /**
     * 指定已连接客户端构造（编程装配，客户端生命周期归调用方）。
     *
     * @param client 已 {@code start()} 的客户端
     */
    public MqttIdempotentProvider(MqttClientWrapper client) {
        this(client, false);
    }

    private MqttIdempotentProvider(MqttClientWrapper client, boolean ownsClient) {
        if (client == null) {
            throw new IllegalArgumentException("MqttClientWrapper 不能为空");
        }
        this.client = client;
        this.ownsClient = ownsClient;
    }

    @Override
    public boolean tryAcquire(String key, Duration ttl) {
        ensureConnected();
        String topic = topicName(key);
        synchronized (lockFor(key)) {
            Status current = readRetained(topic);
            if (current != null && !current.isExpired()) {
                return false;
            }
            publishRetained(topic, PROCESSING, ttl);
            return true;
        }
    }

    @Override
    public void complete(String key, Duration ttl) {
        ensureConnected();
        String topic = topicName(key);
        synchronized (lockFor(key)) {
            publishRetained(topic, DONE, ttl);
        }
    }

    @Override
    public void release(String key) {
        ensureConnected();
        String topic = topicName(key);
        synchronized (lockFor(key)) {
            // 空 retained = 清除保留消息（MQTT 语义）
            client.publish().topic(topic).payload(new byte[0]).retained(true).send();
            retainedCache.remove(topic);
        }
    }

    @Override
    public boolean isProcessed(String key) {
        ensureConnected();
        String topic = topicName(key);
        synchronized (lockFor(key)) {
            Status s = readRetained(topic);
            return s != null && DONE.equals(s.state()) && !s.isExpired();
        }
    }

    @Override
    public String getType() {
        return "mqtt";
    }

    @Override
    public void close() {
        if (ownsClient) {
            try {
                client.close();
            } catch (RuntimeException ignored) {
                // 关闭 best-effort，不阻断
            }
        }
    }

    // ==================== 内部 ====================

    private void ensureConnected() {
        if (!client.isConnected()) {
            try {
                client.start();
            } catch (RuntimeException e) {
                throw new IllegalStateException("MQTT 客户端连接失败（broker 不可达）: " + e.getMessage(), e);
            }
            if (!client.isConnected()) {
                throw new IllegalStateException("MQTT 客户端未连接（broker 不可达或启动未完成）");
            }
        }
    }

    /**
     * 读 topic retained 值：首次订阅并等待保留消息送达（上限 {@link #RETAINED_WAIT_MS}）；
     * 已订阅过的直接读缓存（订阅后新 retained 消息经 handler 持续刷新缓存）。
     */
    private Status readRetained(String topic) {
        String cached = retainedCache.get(topic);
        if (cached != null) {
            return parse(cached);
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> arrived = new AtomicReference<>(null);
        client.onMessage(topic, (t, payload) -> {
            arrived.set(payload);
            retainedCache.put(topic, payload);
            latch.countDown();
        });
        client.subscribe().topic(topic).qos(1).start();
        try {
            latch.await(RETAINED_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 retained 消息被中断: " + topic, e);
        }
        String value = arrived.get();
        return value == null ? null : parse(value);
    }

    private void publishRetained(String topic, String state, Duration ttl) {
        long expiresAt = ttl == null || ttl.isZero() || ttl.isNegative()
                ? System.currentTimeMillis() + Duration.ofMinutes(10).toMillis()
                : System.currentTimeMillis() + ttl.toMillis();
        String payload = state + "|" + expiresAt;
        client.publish().topic(topic).payload(payload.getBytes(StandardCharsets.UTF_8))
                .retained(true).send();
        retainedCache.put(topic, payload);
    }

    private Object lockFor(String key) {
        return keyLocks.computeIfAbsent(key, k -> new Object());
    }

    private static String topicName(String key) {
        String safe = key.replace('/', '_').replace('+', '_').replace('#', '_');
        return PREFIX + safe;
    }

    private static Status parse(String body) {
        int idx = body.lastIndexOf('|');
        if (idx < 0) {
            return new Status(body, 0L);
        }
        try {
            return new Status(body.substring(0, idx), Long.parseLong(body.substring(idx + 1)));
        } catch (NumberFormatException e) {
            return new Status(body, 0L);
        }
    }

    /** retained 状态：状态字 + 到期毫秒（0 表示不过期）。 */
    private record Status(String state, long expiresAt) {
        boolean isExpired() {
            return expiresAt > 0L && expiresAt <= System.currentTimeMillis();
        }
    }
}
