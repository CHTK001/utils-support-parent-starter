package com.chua.common.support.task.idempotent;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 进程内幂等提供者，作为无 KvEngine 环境下的兜底实现。
 *
 * <p>按访问时间惰性过期，不额外启动清理线程；多实例部署时仅保证单进程幂等。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class MemoryIdempotentProvider implements IdempotentProvider {

    /**
     * 处理中
     */
    private static final String PROCESSING = "PROCESSING";

    /**
     * 已完成
     */
    private static final String DONE = "DONE";

    /**
     * 记录：状态 + 过期时间戳
     */
    private record Entry(String state, long expireAt) {
    }

    /**
     * 记录表
     */
    private final ConcurrentHashMap<String, Entry> records = new ConcurrentHashMap<>();

    @Override
    public boolean tryAcquire(String key, Duration ttl) {
        long now = System.currentTimeMillis();
        long expireAt = now + millis(ttl);
        AtomicBoolean acquired = new AtomicBoolean(false);
        records.compute(key, (name, current) -> {
            if (current != null && current.expireAt() > now) {
                return current;
            }
            acquired.set(true);
            return new Entry(PROCESSING, expireAt);
        });
        return acquired.get();
    }

    @Override
    public void complete(String key, Duration ttl) {
        records.put(key, new Entry(DONE, System.currentTimeMillis() + millis(ttl)));
    }

    @Override
    public void release(String key) {
        records.remove(key);
    }

    @Override
    public boolean isProcessed(String key) {
        Entry entry = records.get(key);
        if (entry == null) {
            return false;
        }
        if (entry.expireAt() <= System.currentTimeMillis()) {
            records.remove(key, entry);
            return false;
        }
        return DONE.equals(entry.state());
    }

    @Override
    public String getType() {
        return "memory";
    }

    /**
     * 有效期转毫秒，缺省按 10 分钟。
     *
     * @param ttl 有效期
     * @return 毫秒数
     */
    private static long millis(Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            return Duration.ofMinutes(10).toMillis();
        }
        return ttl.toMillis();
    }
}
