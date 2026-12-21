package com.chua.common.support.network.client;

import com.chua.common.support.concurrent.pool.ObjectPool;
import com.chua.common.support.pool.PooledObjectClient;

/**
 * 支持对象池的客户端接口（{@link Client} 的二级契约）。
 *
 * <p>面向「建立连接有成本、需要复用」的网络客户端：FTP/SSH/SFTP/SMB/数据库代理这类
 * 协议每次握手都要几毫秒到几百毫秒，并发调用时应当复用已经建好的连接，而不是每次新建。
 * 本接口在 {@link Client} 的生命周期之上追加「池大小配置」与「池内借还」两件事。</p>
 *
 * <h2>与 {@link PooledObjectClient} 的关系</h2>
 * <p>{@link PooledObjectClient} 是更早的通用池化契约（面向 {@code ChatClient}/{@code ImageClient}
 * 这类 HTTP 型客户端，语义是「HTTP 连接复用」）。本接口继承它并收窄到网络客户端：
 * <ul>
 *   <li>{@link #pool(Number)} 的返回值固定为 {@link ConfigPoolClient}，保持链式类型不退化；</li>
 *   <li>追加 {@link #borrow()} / {@link #release(Client)}，把「借还」提升为公开契约——
 *       调用方不必知道底层是单例、池还是每次新建；</li>
 *   <li>池的生命周期挂在 {@link #close()} 上：关闭客户端即关闭池并销毁池内空闲实例。</li>
 * </ul>
 *
 * <h2>数量语义（与 {@link PooledObjectClient#pool(Number)} 完全一致）</h2>
 * <ul>
 *   <li>{@code null} 或 {@code <= 1}：<b>单例模式</b>（默认）——所有借出都返回同一实例；</li>
 *   <li>{@code > 1}：<b>池化模式</b>——按指定上限建池，{@link #borrow()} 借、{@link #release} 还；</li>
 *   <li>{@code 0}：<b>关闭池化</b>——每次 {@link #borrow()} 都新建实例，用完 {@link #release} 直接销毁。</li>
 * </ul>
 *
 * <h2>用法</h2>
 * <pre>{@code
 * try (ConfigPoolClient<FtpClient> client = FtpClient.pooled(8)) {
 *     // 借一个连接，用完自动归还（异常也会归还）
 *     try (ObjectPool.PoolGuard<FtpClient> guard = client.guard()) {
 *         guard.get().upload(...);
 *     }
 *
 *     // 或者手动借还
 *     FtpClient conn = client.borrow();
 *     try {
 *         conn.list("/");
 *     } finally {
 *         client.release(conn);
 *     }
 * }
 * }</pre>
 *
 * @param <T> 被池化的客户端类型
 * @author CH
 * @since 4.0.0.51
 */
public interface ConfigPoolClient<T extends Client> extends Client, PooledObjectClient<ConfigPoolClient<T>> {

    /**
     * 设置池大小（链式入口）。
     *
     * <p>返回值固定为本接口类型，避免 {@link PooledObjectClient#pool(Number)} 的泛型退化，
     * 让 {@code client.pool(8).pool(4)} 这类连续配置仍然类型安全。</p>
     *
     * @param size 池大小；{@code null}/≤1 单例，{@code >1} 池化，{@code 0} 关闭池化
     * @return 当前实例，支持链式调用
     */
    @Override
    ConfigPoolClient<T> pool(Number size);

    /**
     * 从池中借出一个可用客户端。
     *
     * <p>按当前模式返回：单例模式返回共享实例；池化模式从池中借（池满阻塞至超时）；
     * 关闭池化时每次新建。**无论哪种模式，用完都应调用 {@link #release(Client)}**，
     * 单例/无池模式下它是安全的空操作，池化模式下才会真正归还。</p>
     *
     * @return 可用客户端实例
     * @throws IllegalStateException 借用失败（池耗尽、超时或建连异常）
     */
    T borrow();

    /**
     * 归还借出的客户端。
     *
     * <p>池化模式归还到池；单例/无池模式为空操作。传 {@code null} 安全忽略。
     * 归还一个不属于本客户端的实例时，实现应当拒绝而不是静默接受（避免把别人的连接塞进本池）。</p>
     *
     * @param client 要归还的实例，可为 null
     */
    void release(T client);

    /**
     * 借出并包装成 try-with-resources 守卫，块结束时自动归还。
     *
     * <p>这是推荐用法：即使块内抛异常也一定会归还，不会泄漏连接。</p>
     * <pre>{@code
     * try (ConfigPoolClient.Guard<FtpClient> guard = client.guard()) {
     *     guard.get().upload(...);
     * }
     * }</pre>
     *
     * @return 守卫对象，永不为 null
     * @throws IllegalStateException 借用失败
     */
    default Guard<T> guard() {
        return new Guard<>(this, borrow());
    }

    /**
     * 当前池的空闲实例数；单例/无池模式返回 0。
     *
     * @return 空闲数
     */
    default int getIdleCount() {
        ObjectPool<T> pool = pool();
        return null == pool ? 0 : pool.getNumIdle();
    }

    /**
     * 当前池的借出实例数；单例/无池模式返回 0。
     *
     * @return 借出数
     */
    default int getActiveCount() {
        ObjectPool<T> pool = pool();
        return null == pool ? 0 : pool.getNumActive();
    }

    /**
     * 是否处于池化模式（池大小 &gt; 1）。
     *
     * <p>与 {@link #isPooled()} 的区别：{@code isPooled()} 判断「是否持有池对象」，
     * 本方法判断「池大小是否真的大于 1」，用于诊断与日志。</p>
     *
     * @return true 表示池化模式
     */
    default boolean isPooling() {
        return getPoolSize() > 1;
    }

    /**
     * 当前的池大小（0 表示关闭池化，1 表示单例）。
     *
     * @return 池大小
     */
    int getPoolSize();

    /**
     * 取底层对象池；单例/无池模式返回 null。
     *
     * @return 对象池，可能为 null
     */
    ObjectPool<T> pool();

    /**
     * {@inheritDoc}
     *
     * <p>{@link PooledObjectClient#getPool()} 的协变收窄：便于调用方直接拿到
     * {@code ObjectPool<T>} 而不必强转。</p>
     *
     * @return 对象池，可能为 null
     */
    @Override
    default ObjectPool<?> getPool() {
        return pool();
    }

    /**
     * 池守卫：借出后自动归还。
     *
     * @param <T> 客户端类型
     */
    final class Guard<T extends Client> implements AutoCloseable {

        /**
         * 所属的池化客户端。
         */
        private final ConfigPoolClient<T> owner;

        /**
         * 借出的实例。
         */
        private final T client;

        /**
         * 是否已归还，避免重复归还。
         */
        private boolean released;

        /**
         * 构造守卫。
         *
         * @param owner  所属池化客户端
         * @param client 借出的实例
         */
        Guard(ConfigPoolClient<T> owner, T client) {
            this.owner = owner;
            this.client = client;
        }

        /**
         * 取借出的实例。
         *
         * @return 客户端实例
         */
        public T get() {
            return client;
        }

        /**
         * 立即归还（幂等）；归还后 {@link #close()} 不会再重复归还。
         */
        public void release() {
            if (!released) {
                released = true;
                owner.release(client);
            }
        }

        @Override
        public void close() {
            release();
        }
    }
}
