package com.chua.common.support.task.idempotent;

/**
 * 兼容旧 SPI 名 {@code memory} 的薄壳，实际实现已收敛到 {@link DefaultIdempotentProvider}。
 *
 * @author CH
 * @since 4.0.0.51
 * @deprecated 使用 {@link DefaultIdempotentProvider#of(String)}，不配置 kv/lock 即内存模式
 */
@Deprecated
public class MemoryIdempotentProvider extends DefaultIdempotentProvider {

    public MemoryIdempotentProvider() {
        super("memory");
    }
}
