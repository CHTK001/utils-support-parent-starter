package com.chua.common.support.task.idempotent;

import com.chua.common.support.spi.ServiceProvider;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 幂等流门户，支持链式配置与受保护执行。
 *
 * <pre>{@code
 * Order order = IdempotentFlow.of("order:pay:" + requestId)
 *         .ttl(Duration.ofMinutes(10))
 *         .execute(() -> pay(requestId));
 * }</pre>
 *
 * <p>执行语义：抢占成功才执行任务；抢占失败（重复/处理中）返回 {@code null}，
 * 由调用方读取当前状态作为幂等响应。任务成功标记完成，失败释放抢占以允许重试。</p>
 *
 * <p>默认按 SPI 查找 {@code kv} 实现（复用现有 KvEngine），不可用时回落
 * {@code memory}；提供者按类型缓存，避免每次执行都新建内存提供者导致幂等失效。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class IdempotentFlow {

    /**
     * 提供者缓存：类型 → 实例
     */
    private static final Map<String, IdempotentProvider> CACHE = new ConcurrentHashMap<>();

    /**
     * 幂等键
     */
    private final String key;

    /**
     * 记录有效期，默认 10 分钟
     */
    private Duration ttl = Duration.ofMinutes(10);

    /**
     * 显式指定的提供者
     */
    private IdempotentProvider provider;

    private IdempotentFlow(String key) {
        this.key = key;
    }

    /**
     * 创建幂等流实例。
     *
     * @param key 幂等键
     * @return 门面实例
     */
    public static IdempotentFlow of(String key) {
        return new IdempotentFlow(key);
    }

    /**
     * 设置记录有效期。
     *
     * @param ttl 有效期；空/零/负数忽略
     * @return this
     */
    public IdempotentFlow ttl(Duration ttl) {
        if (ttl != null && !ttl.isNegative() && !ttl.isZero()) {
            this.ttl = ttl;
        }
        return this;
    }

    /**
     * 指定提供者实例（如宿主注入的 KvEngine 实现）。
     *
     * @param provider 提供者
     * @return this
     */
    public IdempotentFlow provider(IdempotentProvider provider) {
        this.provider = provider;
        return this;
    }

    /**
     * 按类型指定提供者。
     *
     * @param type 提供者类型（kv / memory）
     * @return this
     */
    public IdempotentFlow provider(String type) {
        this.provider = resolve(type);
        return this;
    }

    /**
     * 在幂等保护下执行任务。
     *
     * @param action 待执行任务
     * @param <T>    返回值类型
     * @return 任务结果；重复或处理中返回 null
     */
    public <T> T execute(Supplier<T> action) {
        IdempotentProvider target = provider != null ? provider : resolve("kv");
        if (!target.tryAcquire(key, ttl)) {
            return null;
        }
        boolean completed = false;
        try {
            T result = action.get();
            target.complete(key, ttl);
            completed = true;
            return result;
        } finally {
            if (!completed) {
                target.release(key);
            }
        }
    }

    /**
     * 在幂等保护下执行无返回值任务。
     *
     * @param action 待执行任务
     */
    public void execute(Runnable action) {
        execute(() -> {
            action.run();
            return null;
        });
    }

    /**
     * 判断幂等键是否已处理完成。
     *
     * @return 已完成返回 true
     */
    public boolean isProcessed() {
        return (provider != null ? provider : resolve("kv")).isProcessed(key);
    }

    /**
     * 解析提供者：优先 SPI，其次内存实现。
     *
     * @param type 类型
     * @return 提供者实例
     */
    private static IdempotentProvider resolve(String type) {
        String name = type == null || type.isBlank() ? "kv" : type.trim();
        return CACHE.computeIfAbsent(name, key -> {
            try {
                IdempotentProvider found = ServiceProvider.of(IdempotentProvider.class).getExtension(key);
                if (found != null) {
                    return found;
                }
            } catch (Exception ignored) {
            }
            if (!"memory".equalsIgnoreCase(key)) {
                try {
                    return new KvIdempotentProvider();
                } catch (Exception ignored) {
                }
            }
            return new MemoryIdempotentProvider();
        });
    }
}
