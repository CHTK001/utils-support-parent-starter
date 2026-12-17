package com.chua.common.support.task.idempotent;

import java.time.Duration;

/**
 * 幂等提供者契约。
 *
 * <p>以「抢占 → 执行 → 完成/释放」三段式表达一次幂等操作：</p>
 * <ol>
 *   <li>{@link #tryAcquire(String, Duration)} 原子抢占键，成功者才允许执行业务；</li>
 *   <li>业务成功后 {@link #complete(String, Duration)} 标记已完成；</li>
 *   <li>业务失败时 {@link #release(String)} 释放抢占，允许重试。</li>
 * </ol>
 *
 * <p>实现通过 SPI 注册（{@code META-INF/extensions/...IdempotentProvider}），
 * 默认 {@code kv} 复用现有 KvEngine，{@code memory} 为进程内实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface IdempotentProvider extends AutoCloseable {

    /** 不支持令牌隔离的实现使用的固定令牌 */
    String DEFAULT_TOKEN = "default";

    /**
     * 原子抢占幂等键。
     *
     * @param key 幂等键
     * @param ttl 记录有效期
     * @return 抢占成功返回 true；已完成或正在处理返回 false
     */
    boolean tryAcquire(String key, Duration ttl);

    /**
     * 原子抢占幂等键并返回本次抢占令牌。
     *
     * <p>令牌用于隔离「同一次抢占」：完成/释放时只有令牌仍匹配才生效，避免抢占过期后
     * 被其它请求接手、原执行者晚到又把状态覆盖成已完成（双成功）。</p>
     *
     * @param key 幂等键
     * @param ttl 记录有效期
     * @return 抢占成功返回本次令牌；已被占用返回 null
     */
    default String tryAcquireWithToken(String key, Duration ttl) {
        return tryAcquire(key, ttl) ? DEFAULT_TOKEN : null;
    }

    /**
     * 仅当抢占仍属于该令牌时标记完成。
     *
     * @param key   幂等键
     * @param token 抢占令牌
     * @param ttl   记录有效期
     * @return 标记成功返回 true；令牌已失效（抢占过期或被他人接手）返回 false
     */
    default boolean completeWithToken(String key, String token, Duration ttl) {
        complete(key, ttl);
        return true;
    }

    /**
     * 仅当抢占仍属于该令牌时释放。
     *
     * @param key   幂等键
     * @param token 抢占令牌
     * @return 释放成功返回 true；令牌已失效返回 false
     */
    default boolean releaseWithToken(String key, String token) {
        release(key);
        return true;
    }

    /**
     * 标记幂等键处理完成。
     *
     * @param key 幂等键
     * @param ttl 记录有效期
     */
    void complete(String key, Duration ttl);

    /**
     * 释放抢占（业务失败时调用）。
     *
     * @param key 幂等键
     */
    void release(String key);

    /**
     * 判断幂等键是否已处理完成。
     *
     * @param key 幂等键
     * @return 已处理完成返回 true
     */
    boolean isProcessed(String key);

    /**
     * 是否支持抢占令牌隔离（完成/释放只对自己那次抢占生效）。
     *
     * @return 支持返回 true；false 表示实现只能按键操作，过期抢占可能被晚到者覆盖
     */
    default boolean supportsTokenFencing() {
        return false;
    }

    /**
     * 提供者类型。
     *
     * @return 类型标识
     */
    String getType();

    @Override
    default void close() {
    }
}
