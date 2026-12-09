package com.chua.common.support.task.idempotent;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;

import java.time.Duration;

/**
 * 基于现有 {@link KvEngine} 的幂等提供者。
 *
 * <p>利用 KvEngine 已有的原子比较更新（{@code compareAndSet}）与 TTL 能力实现
 * 「抢占 → 完成 / 释放」：抢占写入 {@code PROCESSING}，完成写入 {@code DONE}。
 * 后端不支持 CAS 时退化为「存在即重复」的非严格实现，但不再引入第二套存储。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class KvIdempotentProvider implements IdempotentProvider {

    /**
     * 处理中状态
     */
    private static final String PROCESSING = "PROCESSING";

    /**
     * 已完成状态
     */
    private static final String DONE = "DONE";

    /**
     * KV 引擎
     */
    private final KvEngine engine;

    /**
     * 使用指定 KV 引擎构造。
     *
     * @param engine KV 引擎
     */
    public KvIdempotentProvider(KvEngine engine) {
        if (engine == null) {
            throw new IllegalArgumentException("KvEngine 不能为空");
        }
        this.engine = engine;
    }

    /**
     * 使用 SPI 发现的首选 KV 引擎构造。
     */
    public KvIdempotentProvider() {
        this(loadEngine());
    }

    @Override
    public boolean tryAcquire(String key, Duration ttl) {
        if (engine.supportsCompareAndSet()) {
            return engine.compareAndSet(key, null, PROCESSING, ttl);
        }
        if (engine.containsKey(key)) {
            return false;
        }
        put(key, PROCESSING, ttl);
        return true;
    }

    @Override
    public void complete(String key, Duration ttl) {
        put(key, DONE, ttl);
    }

    @Override
    public void release(String key) {
        engine.delete(key);
    }

    @Override
    public boolean isProcessed(String key) {
        return DONE.equals(engine.get(key));
    }

    @Override
    public String getType() {
        return "kv";
    }

    /**
     * 按后端 TTL 能力写入。
     *
     * @param key   键
     * @param value 值
     * @param ttl   有效期
     */
    private void put(String key, String value, Duration ttl) {
        if (engine.supportsTtl() && ttl != null) {
            engine.put(key, value, ttl);
        } else {
            engine.put(key, value);
        }
    }

    /**
     * 通过 SPI 发现可用 KV 引擎。
     *
     * @return KV 引擎
     */
    private static KvEngine loadEngine() {
        ServiceProvider<KvEngine> provider = ServiceProvider.of(KvEngine.class);
        KvEngine engine = null;
        try {
            engine = provider.getPriority();
        } catch (Exception ignored) {
        }
        if (engine != null) {
            return engine;
        }
        for (String name : new String[]{"redis", "jdbc", "rocksdb", "chronicle"}) {
            try {
                engine = provider.getExtension(name);
            } catch (Exception ignored) {
            }
            if (engine != null) {
                return engine;
            }
        }
        throw new IllegalStateException("未找到可用的 KvEngine 实现");
    }
}
