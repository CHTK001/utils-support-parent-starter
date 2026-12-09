package com.chua.common.support.task.idempotent;

import com.chua.common.support.spi.ServiceProvider;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 幂等流门面。
 *
 * <pre>{@code
 * IdempotentFlow.of("order:pay").ttl(Duration.ofMinutes(10)).execute(requestId, () -> pay(requestId));
 * }</pre>
 *
 * <p>{@link #of(String)} 的 name 表示一类幂等场景，不是单次幂等键；同名 Flow 在进程内静态单例，
 * 避免每次请求重新解析提供者。真正的幂等键由 {@code execute(key, action)} 传入。</p>
 *
 * <p>执行语义：抢占成功才执行任务；抢占失败（重复/处理中）返回 {@code null}，
 * 由调用方读取当前状态作为幂等响应。任务成功标记完成，失败释放抢占以允许重试。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class IdempotentFlow {

    /** 按名称缓存的 Flow 单例 */
    private static final Map<String, IdempotentFlow> FLOWS = new ConcurrentHashMap<>();

    /** 场景名称 */
    private final String name;

    /** 记录有效期，默认 10 分钟 */
    private Duration ttl = Duration.ofMinutes(10);

    /** 显式指定的提供者 */
    private volatile IdempotentProvider provider;

    private IdempotentFlow(String name) {
        this.name = name;
    }

    /**
     * 按名称获取幂等流单例。名称相同返回同一实例。
     *
     * @param name 场景名称
     * @return 单例门面
     */
    public static IdempotentFlow of(String name) {
        String key = name == null || name.isBlank() ? "default" : name.trim();
        return FLOWS.computeIfAbsent(key, IdempotentFlow::new);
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
     * 指定提供者实例。
     *
     * @param provider 提供者
     * @return this
     */
    public IdempotentFlow provider(IdempotentProvider provider) {
        this.provider = provider;
        return this;
    }

    /**
     * 按 SPI 名指定提供者；未找到时回落默认实现。
     *
     * @param type 提供者 SPI 名（kv / lock / memory / default）
     * @return this
     */
    public IdempotentFlow provider(String type) {
        this.provider = resolve(type);
        return this;
    }

    /**
     * 在幂等保护下执行任务。
     *
     * @param key    业务幂等键
     * @param action 待执行任务
     * @param <T>    返回值类型
     * @return 任务结果；重复或处理中返回 null
     */
    public <T> T execute(String key, Supplier<T> action) {
        IdempotentProvider target = provider != null ? provider : resolve("default");
        String idempotentKey = name + ":" + key;
        if (!target.tryAcquire(idempotentKey, ttl)) {
            return null;
        }
        boolean completed = false;
        try {
            T result = action.get();
            target.complete(idempotentKey, ttl);
            completed = true;
            return result;
        } finally {
            if (!completed) {
                target.release(idempotentKey);
            }
        }
    }

    /**
     * 无返回值任务。
     *
     * @param key    业务幂等键
     * @param action 待执行任务
     */
    public void execute(String key, Runnable action) {
        execute(key, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 判断幂等键是否已处理完成。
     *
     * @param key 业务幂等键
     * @return 已完成返回 true
     */
    public boolean isProcessed(String key) {
        return (provider != null ? provider : resolve("default")).isProcessed(name + ":" + key);
    }

    /** 场景名称。 */
    public String name() {
        return name;
    }

    /**
     * 解析提供者：优先 SPI，未找到回落默认实现。
     *
     * @param type 提供者类型
     * @return 提供者实例
     */
    private static IdempotentProvider resolve(String type) {
        String name = type == null || type.isBlank() ? "default" : type.trim();
        try {
            IdempotentProvider found = ServiceProvider.of(IdempotentProvider.class).getExtension(name);
            if (found != null) {
                return found;
            }
        } catch (Exception ignored) {
        }
        return DefaultIdempotentProvider.of(name);
    }
}
