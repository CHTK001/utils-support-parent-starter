package com.chua.common.support.task.idempotent;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内幂等提供者：{@code ConcurrentHashMap.compute} 条目级原子抢占。
 *
 * <p>此前本类只是委托 {@link DefaultIdempotentProvider} 的薄壳，走的是「先查后写」
 * 非严格分支（无 CAS 时 {@code getState} 再 {@code setState}），并发下两个线程可同时
 * 抢占成功。现改为独立实现：抢占、完成、释放、过期全部在 {@code compute} 内一次完成，
 * 同一键的并发调用只允许一者进入业务；过期键在访问时惰性剔除并可重新抢占。
 * 仅单实例有效，跨进程请选 {@code kv}/{@code lock}/{@code file} 模式。</p>
 *
 * <p>{@code ttl} 非空时记录到期时间，{@code isProcessed} 在 DONE 过期后返回 false；
 * {@code ttl} 为空按 10 分钟缺省（与 Default 的内存回退同口径）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class MemoryIdempotentProvider implements IdempotentProvider {

    private static final String PROCESSING = "PROCESSING";
    private static final String DONE = "DONE";
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(10);

    /** 键 → 状态 + 到期毫秒；compute 内原子读写。 */
    private final ConcurrentHashMap<String, Entry> states = new ConcurrentHashMap<>();

    public MemoryIdempotentProvider() {
    }

    @Override
    public boolean tryAcquire(String key, Duration ttl) {
        long expiresAt = expiry(ttl);
        boolean[] won = {false};
        states.compute(key, (k, current) -> {
            if (current != null && current.expiresAt > System.currentTimeMillis()) {
                return current;
            }
            won[0] = true;
            return new Entry(PROCESSING, expiresAt);
        });
        return won[0];
    }

    @Override
    public void complete(String key, Duration ttl) {
        long expiresAt = expiry(ttl);
        states.compute(key, (k, current) -> {
            if (current != null && current.expiresAt > System.currentTimeMillis()) {
                return new Entry(DONE, expiresAt);
            }
            return current == null ? new Entry(DONE, expiresAt) : current;
        });
    }

    @Override
    public void release(String key) {
        states.remove(key);
    }

    @Override
    public boolean isProcessed(String key) {
        Entry entry = states.get(key);
        if (entry == null) {
            return false;
        }
        if (entry.expiresAt <= System.currentTimeMillis()) {
            states.remove(key, entry);
            return false;
        }
        return DONE.equals(entry.state);
    }

    @Override
    public String getType() {
        return "memory";
    }

    private long expiry(Duration ttl) {
        Duration effective = (ttl == null || ttl.isZero() || ttl.isNegative()) ? DEFAULT_TTL : ttl;
        return System.currentTimeMillis() + effective.toMillis();
    }

    /** 状态条目：值 + 到期毫秒。 */
    private record Entry(String state, long expiresAt) {
    }
}
