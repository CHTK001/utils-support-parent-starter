package com.chua.common.support.task.idempotent;

/**
 * 锁模式幂等提供者：SPI 名 {@code lock}。
 *
 * <p>此前 {@code lock} 索引直接指向 {@link DefaultIdempotentProvider} 的无参实例，而该实例
 * 未配置任何 {@code LockProvider}：{@code getType()} 返回 {@code memory}、抢占走进程内状态判断，
 * 调用方按名选 {@code lock} 却静默拿到 memory 语义。本类补上锁配置——按幂等键经
 * {@code LockFlow} 取 {@code object} 锁（{@code LockFlow} 缺省类型即 {@code object}），
 * 先加锁再做状态判读，成功后标记 DONE。</p>
 *
 * <p>缺省 {@code object} 只保证单 JVM 内互斥。需要跨实例互斥时用带参构造显式指定锁类型
 * （如 {@code redis}，需宿主装对应 {@code LockProvider}），或直接
 * {@code DefaultIdempotentProvider.of("x").lock("redis", 3000)}；不冒充跨进程。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class LockIdempotentProvider extends DefaultIdempotentProvider {

    /** 缺省锁等待毫秒（与 {@link DefaultIdempotentProvider} 的 waitMillis 缺省一致）。 */
    private static final long DEFAULT_WAIT_MILLIS = 3000L;

    public LockIdempotentProvider() {
        this("object", DEFAULT_WAIT_MILLIS);
    }

    /**
     * 指定锁类型构造。
     *
     * @param lockType   LockProvider SPI 名（object / redis / ...）
     * @param waitMillis 等待锁的最长毫秒
     */
    public LockIdempotentProvider(String lockType, long waitMillis) {
        super("lock");
        lock(lockType, Math.max(1L, waitMillis));
    }
}
