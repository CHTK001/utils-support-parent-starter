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

    /**
     * 原子抢占幂等键。
     *
     * @param key 幂等键
     * @param ttl 记录有效期
     * @return 抢占成功返回 true；已完成或正在处理返回 false
     */
    boolean tryAcquire(String key, Duration ttl);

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
     * 提供者类型。
     *
     * @return 类型标识
     */
    String getType();

    @Override
    default void close() {
    }
}
