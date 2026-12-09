package com.chua.common.support.task.idempotent;

import com.chua.common.support.lang.datasource.kv.KvEngine;

/**
 * 兼容旧 SPI 名 {@code kv} 的薄壳，实际实现已收敛到 {@link DefaultIdempotentProvider}。
 *
 * @author CH
 * @since 4.0.0.51
 * @deprecated 使用 {@link DefaultIdempotentProvider#of(String)} 并链式配置 kv
 */
@Deprecated
public class KvIdempotentProvider extends DefaultIdempotentProvider {

    public KvIdempotentProvider(KvEngine engine) {
        super("kv");
        kv(engine);
    }

    public KvIdempotentProvider() {
        super("kv");
        kv("");
    }
}
