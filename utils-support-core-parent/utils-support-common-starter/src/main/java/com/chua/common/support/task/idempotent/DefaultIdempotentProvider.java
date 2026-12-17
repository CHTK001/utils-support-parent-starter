package com.chua.common.support.task.idempotent;

import com.chua.common.support.concurrent.lock.LockFlow;
import com.chua.common.support.concurrent.lock.LockProvider;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 幂等提供者默认实现。
 *
 * <p>一个实现覆盖两种模式，通过链式配置选择：</p>
 * <ul>
 *   <li><b>kv 模式</b>：{@link #kv(KvEngine)} 或 {@link #kv(String)}，后端支持 CAS 时原子抢占，KV 同时保存
 *       {@code PROCESSING}/{@code DONE} 状态；</li>
 *   <li><b>lock 模式</b>：{@link #lock(LockProvider)} 或 {@link #lock(String, long)}，LockProvider 负责互斥，
 *       KV（或进程内状态）只负责防重放记录；</li>
 *   <li>两者都不配置时退化为进程内状态，仅单实例有效。</li>
 * </ul>
 *
 * <p>抢占成功前必须拿到执行权：lock 模式下先加锁再写状态，成功后状态标记为 DONE；
 * 重复请求在锁内读到 DONE/PROCESSING 直接返回 false，不重复执行业务。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class DefaultIdempotentProvider implements IdempotentProvider {

    /** 处理中状态 */
    private static final String PROCESSING = "PROCESSING";

    /** 已完成状态 */
    private static final String DONE = "DONE";

    /** 流程名称（用于诊断，也作为默认键） */
    private final String name;

    /** KV 引擎；为空时只使用进程内状态 */
    private KvEngine engine;

    /** 直接指定的锁实例；与 lockType 二选一 */
    private LockProvider lock;

    /** 锁 SPI 名称；按幂等键动态创建锁 */
    private String lockType;

    /** 锁等待毫秒 */
    private long waitMillis = 3000L;

    /**
     * 严格模式：按名取不到锁实现时抛错，不回落本地对象锁。
     *
     * <p>默认 false 保持历史行为；分布式幂等必须开启（由调用方按配置决定）。</p>
     */
    private boolean strictLock;

    /** lock 模式下已持有的锁，按幂等键索引 */
    private final Map<String, LockProvider> heldLocks = new ConcurrentHashMap<>();

    /** 无 KV 时的进程内状态：状态 + 到期毫秒 */
    private final Map<String, Entry> memory = new ConcurrentHashMap<>();

    public DefaultIdempotentProvider() {
        this("idempotent");
    }

    public DefaultIdempotentProvider(String name) {
        this.name = name == null || name.isBlank() ? "idempotent" : name;
    }

    /** 创建指定名称的提供者。 */
    public static DefaultIdempotentProvider of(String name) {
        return new DefaultIdempotentProvider(name);
    }

    /** 配置 KV 引擎实例。 */
    public DefaultIdempotentProvider kv(KvEngine engine) {
        this.engine = engine;
        return this;
    }

    /**
     * 按 SPI 名称配置 KV 引擎；空白名称取优先级最高的实现。
     */
    public DefaultIdempotentProvider kv(String spiName) {
        ServiceProvider<KvEngine> provider = ServiceProvider.of(KvEngine.class);
        KvEngine resolved = spiName == null || spiName.isBlank()
                ? provider.getPriority()
                : provider.getExtension(spiName);
        if (resolved == null) {
            throw new IllegalStateException("未找到 KvEngine SPI 实现: " + spiName);
        }
        this.engine = resolved;
        return this;
    }

    /** 配置锁实例（所有幂等键共用该锁，调用方负责其生命周期）。 */
    public DefaultIdempotentProvider lock(LockProvider lock) {
        this.lock = lock;
        this.lockType = null;
        return this;
    }

    /**
     * 按 SPI 名称配置锁；每个幂等键通过 LockFlow 动态创建独立锁。
     *
     * @param spiName    LockProvider SPI 名（object / redis / ...）
     * @param waitMillis 等待锁的最长毫秒
     */
    public DefaultIdempotentProvider lock(String spiName, long waitMillis) {
        this.lockType = spiName == null || spiName.isBlank() ? "object" : spiName;
        this.waitMillis = Math.max(1, waitMillis);
        this.lock = null;
        return this;
    }

    /** 设置锁等待毫秒。 */
    public DefaultIdempotentProvider waitMillis(long waitMillis) {
        this.waitMillis = Math.max(1, waitMillis);
        return this;
    }

    /**
     * 设置严格模式：按名取不到锁实现时抛错，而不是静默回落本地对象锁。
     *
     * @param strict true 表示严格
     * @return this
     */
    public DefaultIdempotentProvider strictLock(boolean strict) {
        this.strictLock = strict;
        return this;
    }

    @Override
    public boolean tryAcquire(String key, Duration ttl) {
        if (isLocked()) {
            return tryAcquireWithLock(key, ttl);
        }
        if (engine != null && engine.supportsCompareAndSet()) {
            // 无 TTL 的后端（如 FileKvEngine）契约要求 ttl 为 null，传非空会直接抛异常；
            // 有 TTL 的后端才把幂等有效期下推。判读能力位而不是捕获异常做流程判断。
            return engine.compareAndSet(key, null, PROCESSING,
                    engine.supportsTtl() ? ttl : null);
        }
        // 无 CAS 的 KV 只能做非严格判断；跨实例原子性请用 lock 模式
        String state = getState(key);
        if (state != null) {
            return false;
        }
        setState(key, PROCESSING, ttl);
        return true;
    }

    @Override
    public String tryAcquireWithToken(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        if (isLocked()) {
            return tryAcquireWithLock(key, ttl, token) ? token : null;
        }
        if (engine != null && engine.supportsCompareAndSet()) {
            boolean acquired = engine.compareAndSet(key, null, claimState(token),
                    engine.supportsTtl() ? ttl : null);
            return acquired ? token : null;
        }
        // 无 CAS 的后端只能先查后写（与 tryAcquire 同口径），令牌仍能在完成阶段拦住过期抢占
        if (getState(key) != null) {
            return null;
        }
        setState(key, claimState(token), ttl);
        return token;
    }

    @Override
    public boolean completeWithToken(String key, String token, Duration ttl) {
        boolean matched;
        if (engine != null && !isLocked() && engine.supportsCompareAndSet()) {
            // 令牌不匹配说明抢占已过期并被其它请求接手：不覆盖成 DONE，调用方据此判定结果失效
            matched = engine.compareAndSet(key, claimState(token), DONE, engine.supportsTtl() ? ttl : null);
        } else {
            matched = replaceState(key, claimState(token), DONE, ttl);
        }
        unlock(key);
        return matched;
    }

    @Override
    public boolean releaseWithToken(String key, String token) {
        String claim = claimState(token);
        boolean matched;
        if (engine != null && engine.supportsCompareAndSet()) {
            matched = engine.compareAndSet(key, claim, null, null);
        } else if (engine != null) {
            matched = claim.equals(engine.get(key));
            if (matched) {
                engine.delete(key);
            }
        } else {
            Entry existing = memory.get(key);
            matched = existing != null && claim.equals(existing.state());
            if (matched) {
                memory.remove(key, existing);
            }
        }
        if (matched) {
            unlock(key);
        }
        return matched;
    }

    @Override
    public void complete(String key, Duration ttl) {
        // CAS 后端 complete 时同步续期：否则抢占记录先过期、DONE 还没来得及写，窗口内可重复执行。
        // 认当前状态做比较更新（兼容 PROCESSING 与 PROCESSING:<token> 两种抢占记录）。
        String current = getState(key);
        if (current == null) {
            setState(key, DONE, ttl);
        } else {
            replaceState(key, current, DONE, ttl);
        }
        unlock(key);
    }

    @Override
    public void release(String key) {
        removeState(key);
        unlock(key);
    }

    @Override
    public boolean isProcessed(String key) {
        return DONE.equals(getState(key));
    }

    @Override
    public boolean supportsTokenFencing() {
        return true;
    }

    @Override
    public String getType() {
        if ("file".equalsIgnoreCase(name)) {
            return engine != null ? "file" : "memory";
        }
        if (engine != null && !isLocked()) {
            return "kv";
        }
        if (isLocked()) {
            return "lock";
        }
        return "memory";
    }

    /** 是否启用锁模式。 */
    private boolean isLocked() {
        return lock != null || lockType != null;
    }

    /** 锁模式抢占：先拿锁，再在锁内判断状态。 */
    private boolean tryAcquireWithLock(String key, Duration ttl) {
        return tryAcquireWithLock(key, ttl, null);
    }

    /** 锁模式抢占（带令牌）：先拿锁，再在锁内判断状态并写入带令牌的抢占记录。 */
    private boolean tryAcquireWithLock(String key, Duration ttl, String token) {
        LockProvider provider = lock != null
                ? lock
                : LockFlow.of(key).lockType(lockType).waitTime(waitMillis).strict(strictLock).provider();
        if (!provider.tryLock((int) Math.min(waitMillis, Integer.MAX_VALUE), TimeUnit.MILLISECONDS)) {
            return false;
        }
        String state = getState(key);
        if (state != null) {
            provider.unlock();
            return false;
        }
        setState(key, token == null ? PROCESSING : claimState(token), ttl);
        heldLocks.put(key, provider);
        return true;
    }

    /** 抢占记录的令牌化状态。 */
    private static String claimState(String token) {
        return PROCESSING + ":" + (token == null ? DEFAULT_TOKEN : token);
    }

    /**
     * 仅当当前状态等于预期时替换（内存与无 CAS 的 KV 用先查后写兜底）。
     *
     * @return 替换成功返回 true；状态已被改动返回 false
     */
    private boolean replaceState(String key, String expected, String state, Duration ttl) {
        if (engine != null) {
            if (engine.supportsCompareAndSet()) {
                return engine.compareAndSet(key, expected, state, engine.supportsTtl() ? ttl : null);
            }
            if (!expected.equals(engine.get(key))) {
                return false;
            }
            setState(key, state, ttl);
            return true;
        }
        Entry existing = memory.get(key);
        if (existing == null || !expected.equals(existing.state())) {
            return false;
        }
        long millis = ttl == null || ttl.isZero() || ttl.isNegative()
                ? Duration.ofMinutes(10).toMillis()
                : ttl.toMillis();
        memory.put(key, new Entry(state, System.currentTimeMillis() + millis));
        return true;
    }

    /** 释放指定幂等键持有的锁。 */
    private void unlock(String key) {
        LockProvider provider = heldLocks.remove(key);
        if (provider != null) {
            provider.unlock();
        }
    }

    /** 读取状态：优先 KV，其次进程内。 */
    private String getState(String key) {
        if (engine != null) {
            return engine.get(key);
        }
        Entry entry = memory.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expireAt() <= System.currentTimeMillis()) {
            memory.remove(key, entry);
            return null;
        }
        return entry.state();
    }

    /** 写入状态并带 TTL。 */
    private void setState(String key, String state, Duration ttl) {
        if (engine != null) {
            if (engine.supportsTtl() && ttl != null) {
                engine.put(key, state, ttl);
            } else {
                engine.put(key, state);
            }
            return;
        }
        long millis = ttl == null || ttl.isZero() || ttl.isNegative()
                ? Duration.ofMinutes(10).toMillis()
                : ttl.toMillis();
        memory.put(key, new Entry(state, System.currentTimeMillis() + millis));
    }

    /** 删除状态。 */
    private void removeState(String key) {
        if (engine != null) {
            engine.delete(key);
        } else {
            memory.remove(key);
        }
    }

    /** 进程内状态条目。 */
    private record Entry(String state, long expireAt) {
    }
}
