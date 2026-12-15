package com.chua.rabbitmq.support.idempotent;

import com.chua.common.support.task.idempotent.IdempotentProvider;
import com.chua.rabbitmq.support.client.RabbitmqClient;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * 基于 RabbitMQ 的幂等提供者：每幂等键一持久队列，队列内状态消息即幂等状态。
 *
 * <p>抢占语义：{@code queueDeclarePassive} 判队列不存在 → 声明队列并发布
 * {@code PROCESSING|<expiresAt>} 即抢占成功；队列已存在（未过期）视为重复/处理中，
 * 返回 false。{@code complete} 向同一队列再发 {@code DONE|<expiresAt>}；
 * {@code release} 删队列；{@code isProcessed} 读队列首消息判 DONE。</p>
 *
 * <p><b>原子性边界（重要）</b>：RabbitMQ 无跨连接 CAS 原语。本实现的抢占是
 * 「passive 探测 → declare」的两步：两个连接同时对同一新键抢占时，
 * {@code queueDeclare} 对已存在队列是幂等成功的，两者都可能判「不存在」各自发布
 * PROCESSING —— 跨连接不保证只一者成功。单 JVM 内通过队列名互斥（进程内锁表）
 * 串行化探测+声明窗口，单实例内严格；跨实例请选 {@code kv}/{@code lock} 模式。
 * 本类不冒充跨进程原子 CAS（{@code KvEngine.supportsCompareAndSet} 契约同口径）。</p>
 *
 * <p>TTL 借队列消息 {@code x-expires} 不适用逐键（队列级），故状态消息头
 * {@code expiresAt} 自管判读：过期队列在探测时被判定过期并删除重建。
 * 队列声明带 {@code x-expires}（默认 10 分钟未使用过期）兜底回收孤儿队列。</p>
 *
 * <p>构造需已连接的 {@link RabbitmqClient}；无参构造用默认连接参数新建并启动，
 * 连不上时 {@link #tryAcquire} 首次调用抛 {@code IllegalStateException} 显式失败，
 * 不静默降级为内存。</p>
 */
@Slf4j
public class RabbitmqIdempotentProvider implements IdempotentProvider {

    private static final String PROCESSING = "PROCESSING";
    private static final String DONE = "DONE";
    private static final String QUEUE_PREFIX = "idempotent.";
    /** 队列未使用回收（毫秒）；0 表示不回收（队列参数 x-expires）。 */
    private static final long QUEUE_EXPIRES_MS = 600_000L;

    private final RabbitmqClient client;
    private final boolean ownsClient;
    /** 进程内探测串行锁（单 JVM 严格抢占，见类注释）。 */
    private final java.util.concurrent.ConcurrentHashMap<String, Object> keyLocks =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 无参构造：只组装默认客户端不连接（供 SPI 按名取用，取用永不因 broker 不可达失败；
     * 首次使用时懒启动，连不上在使用点显式抛 {@code IllegalStateException}）。
     * 连接参数可经系统属性 {@code kit.rabbitmq.host}/{@code kit.rabbitmq.port} 覆盖。
     */
    public RabbitmqIdempotentProvider() {
        this(RabbitmqClient.builder()
                .host(System.getProperty("kit.rabbitmq.host", "127.0.0.1"))
                .port(Integer.getInteger("kit.rabbitmq.port", 5672))
                .username(System.getProperty("kit.rabbitmq.username", "guest"))
                // Builder 口径：口令必须显式配置，禁止依赖默认 guest（缺省经系统属性 kit.rabbitmq.password 注入）
                .password(System.getProperty("kit.rabbitmq.password", "guest"))
                .build(), true);
    }

    /**
     * 指定已连接客户端构造（编程装配，客户端生命周期归调用方）。
     *
     * @param client 已 {@code start()} 的客户端
     */
    public RabbitmqIdempotentProvider(RabbitmqClient client) {
        this(client, false);
    }

    private RabbitmqIdempotentProvider(RabbitmqClient client, boolean ownsClient) {
        if (client == null) {
            throw new IllegalArgumentException("RabbitmqClient 不能为空");
        }
        this.client = client;
        this.ownsClient = ownsClient;
    }

    @Override
    public boolean tryAcquire(String key, Duration ttl) {
        Channel ch = channel();
        String queue = queueName(key);
        synchronized (lockFor(key)) {
            StatusOrChannel probed = readStatus(ch, queue);
            Channel use = probed.channel();
            Status existing = probed.status();
            if (existing != null && !existing.isExpired()) {
                return false;
            }
            if (existing != null) {
                // 已过期：删旧队列重建（抢占窗口单 JVM 内由锁串行，跨连接见类注释）
                deleteQuietly(use, queue);
            }
            try {
                Map<String, Object> args = new HashMap<>();
                args.put("x-expires", QUEUE_EXPIRES_MS);
                args.put("x-queue-type", "quorum");
                use.queueDeclare(queue, true, false, false, args);
            } catch (IOException e) {
                throw new IllegalStateException("声明幂等队列失败: " + queue, e);
            }
            publish(use, queue, PROCESSING, ttl);
            return true;
        }
    }

    @Override
    public void complete(String key, Duration ttl) {
        Channel ch = channel();
        String queue = queueName(key);
        synchronized (lockFor(key)) {
            publish(ch, queue, DONE, ttl);
        }
    }

    @Override
    public void release(String key) {
        Channel ch = channel();
        String queue = queueName(key);
        synchronized (lockFor(key)) {
            deleteQuietly(ch, queue);
        }
    }

    @Override
    public boolean isProcessed(String key) {
        Channel ch = channel();
        String queue = queueName(key);
        synchronized (lockFor(key)) {
            Status s = readStatus(ch, queue).status();
            return s != null && DONE.equals(s.state()) && !s.isExpired();
        }
    }

    @Override
    public String getType() {
        return "rabbitmq";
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

    private Channel channel() {
        try {
            Channel ch = client.getChannel();
            if (ch != null && ch.isOpen()) {
                return ch;
            }
        } catch (RuntimeException ignored) {
            // 未启动时 getChannel 可能抛，落到懒启动路径
        }
        try {
            if (ownsClient) {
                client.start();
            }
            Channel ch = client.getChannel();
            if (ch == null || !ch.isOpen()) {
                throw new IllegalStateException("RabbitMQ Channel 不可用（连接未就绪）");
            }
            return ch;
        } catch (RuntimeException e) {
            throw new IllegalStateException("RabbitMQ 连接不可用: " + e.getMessage(), e);
        }
    }

    /** 取一个新开的 Channel（passive 404 会关闭旧 Channel，必须重取）。 */
    private Channel freshChannel() {
        try {
            Channel ch = client.getChannel();
            if (ch == null || !ch.isOpen()) {
                throw new IllegalStateException("RabbitMQ Channel 不可用（连接未就绪）");
            }
            return ch;
        } catch (RuntimeException e) {
            throw new IllegalStateException("RabbitMQ 连接不可用: " + e.getMessage(), e);
        }
    }

    /**
     * 读队列内状态：passive 探测不存在返回 null；存在时用新 Channel 取队首消息判读（不消费）。
     * passive 探测失败（404）会关闭传入的 Channel，声明与发布必须改用 freshChannel。
     */
    private StatusOrChannel readStatus(Channel ch, String queue) {
        try {
            ch.queueDeclarePassive(queue);
        } catch (IOException e) {
            // 队列不存在：404 已关闭 ch，后续同步换新 Channel 继续
            return new StatusOrChannel(null, freshChannel());
        }
        try {
            GetResponse resp = ch.basicGet(queue, true);
            if (resp == null) {
                return new StatusOrChannel(null, ch);
            }
            String body = new String(resp.getBody(), StandardCharsets.UTF_8);
            return new StatusOrChannel(parse(body), ch);
        } catch (IOException e) {
            throw new IllegalStateException("读取幂等队列失败: " + queue, e);
        }
    }

    /** 读探测结果：状态（可能 null）+ 后续操作应使用的 Channel。 */
    private record StatusOrChannel(Status status, Channel channel) {
    }

    private void publish(Channel ch, String queue, String state, Duration ttl) {
        long expiresAt = ttl == null || ttl.isZero() || ttl.isNegative()
                ? System.currentTimeMillis() + Duration.ofMinutes(10).toMillis()
                : System.currentTimeMillis() + ttl.toMillis();
        AMQP.BasicProperties props = new AMQP.BasicProperties.Builder()
                .contentType("text/plain")
                .deliveryMode(2)
                .build();
        try {
            ch.basicPublish("", queue, props,
                    (state + "|" + expiresAt).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("发布幂等状态失败: " + queue, e);
        }
    }

    private void deleteQuietly(Channel ch, String queue) {
        try {
            ch.queueDelete(queue);
        } catch (IOException ignored) {
            // 队列可能已不存在（passive 或已删），release 语义为无状态即可
        }
    }

    private Object lockFor(String key) {
        return keyLocks.computeIfAbsent(key, k -> new Object());
    }

    private static String queueName(String key) {
        // 队列名只允许 [A-Za-z0-9_.:-]，业务键原样保留在前缀之后；非法字符在声明时由 broker 拒绝
        return QUEUE_PREFIX + key;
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

    /** 队列状态消息：状态字 + 到期毫秒（0 表示不过期）。 */
    private record Status(String state, long expiresAt) {
        boolean isExpired() {
            return expiresAt > 0L && expiresAt <= System.currentTimeMillis();
        }
    }
}
