package com.chua.common.support.network.client;

import com.chua.common.support.concurrent.pool.GenericObjectPool;
import com.chua.common.support.concurrent.pool.ObjectFactory;
import com.chua.common.support.concurrent.pool.ObjectPool;
import com.chua.common.support.concurrent.pool.ObjectPoolConfig;
import lombok.extern.slf4j.Slf4j;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 池化客户端抽象基类：把「建连有成本的网络客户端」包成可借还的池。
 *
 * <p>实现 {@link ConfigPoolClient}，对上暴露 {@link #borrow()} / {@link #release(Client)}
 * 与池大小配置，对下用 {@link GenericObjectPool} 管实例，并复用
 * {@code pool/PooledObjectClient} 的数量语义（{@code null}/≤1 单例、{@code >1} 池化、{@code 0} 关闭池化）。</p>
 *
 * <h2>两种子类形态</h2>
 * <ol>
 *   <li><b>包装器形态</b>（推荐）：子类实现协议方法，内部统一写成
 *       {@code try (Guard<T> guard = guard()) { return guard.get().xxx(); }}。
 *       自身不是 {@code T}，借出的是池内实例。</li>
 *   <li><b>自身即实例形态</b>：子类本身就是 {@code T}，用 {@link #AbstractConfigPoolClient(Object)}
 *       构造。此时单例/无池模式下 {@link #borrow()} 返回 {@code this}，
 *       <b>池化模式会抛 {@link IllegalStateException}</b>——一个对象不能既当池又当池内实例。</li>
 * </ol>
 *
 * <h2>为什么不用既有的 {@code pool/AbstractPooledClient}</h2>
 * <p>那个类的 {@code borrowClient()} / {@code returnClient()} 是 {@code protected}，
 * 只能给子类内部用，没法成为对外契约；而且它不实现 {@link Client}，
 * 生命周期（{@link Client#isConnected()}、{@link Client#close()} 关池）无处挂。
 * 本类保留相同的数量语义与 {@link ObjectPool} 实现，只把借还提升为公开 API 并接上 {@link Client}。</p>
 *
 * <h2>池的关闭</h2>
 * <p>{@link #close()} 会先关池（销毁池内空闲实例，池内实例若是 {@link AutoCloseable} 会被 {@code close()}），
 * 再关自身（若子类覆写了 {@link #doClose()}）。{@link #close()} 幂等。</p>
 *
 * @param <T> 被池化的客户端类型
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public abstract class AbstractConfigPoolClient<T extends Client> implements ConfigPoolClient<T> {

    /**
     * 模式：关闭池化，每次新建。
     */
    protected static final int MODE_DISABLED = 0;

    /**
     * 模式：单例，所有借出共享同一实例（默认）。
     */
    protected static final int MODE_SINGLETON = 1;

    /**
     * 当前模式：0=无池，1=单例，>1=池化大小。
     */
    private volatile int poolMode = MODE_SINGLETON;

    /**
     * 单例实例（单例模式下懒创建）。
     */
    private volatile T singleton;

    /**
     * 对象池（仅池化模式下非 null）。
     */
    private volatile ObjectPool<T> objectPool;

    /**
     * 新实例工厂；为 null 表示「自身即实例」形态。
     */
    private final Supplier<T> factory;

    /**
     * 借出前的实例配置回调（可为 null）。
     *
     * <p>注意：它会在<b>每次借出</b>时对实例执行，因此只应做「重置连接状态」这类轻量动作，
     * 不要在这里重新建连——建连属于工厂的职责。</p>
     */
    private final Function<T, T> configurator;

    /**
     * 借出超时（毫秒），仅池化模式有效。
     */
    private final long borrowTimeoutMillis;

    /**
     * 是否已关闭。
     */
    private volatile boolean closed;

    /**
     * 包装器形态构造：由工厂创建池内实例，自身不是 {@code T}。
     *
     * @param factory            新实例工厂，必填
     * @param configurator       借出时的实例配置回调，可为 null
     * @param borrowTimeoutMillis 借出超时（毫秒，≤0 用默认 3000ms）
     */
    protected AbstractConfigPoolClient(Supplier<T> factory,
                                       Function<T, T> configurator,
                                       long borrowTimeoutMillis) {
        this.factory = Objects.requireNonNull(factory, "factory 不能为 null；若自身即实例形态请用 AbstractConfigPoolClient(Object)");
        this.configurator = configurator;
        this.borrowTimeoutMillis = borrowTimeoutMillis > 0 ? borrowTimeoutMillis : 3000L;
    }

    /**
     * 包装器形态构造（无配置回调、默认借出超时）。
     *
     * @param factory 新实例工厂，必填
     */
    protected AbstractConfigPoolClient(Supplier<T> factory) {
        this(factory, null, 0L);
    }

    /**
     * 自身即实例形态构造：{@link #borrow()} 返回 {@code this}，不支持池化。
     *
     * @param selfMarker 仅用于区分重载，传任意非 null 值
     */
    protected AbstractConfigPoolClient(Object selfMarker) {
        this.factory = null;
        this.configurator = null;
        this.borrowTimeoutMillis = 3000L;
    }

    // ------------------------------------------------------------------
    // 池配置
    // ------------------------------------------------------------------

    @Override
    public final ConfigPoolClient<T> pool(Number size) {
        configurePool(size);
        return this;
    }

    /**
     * 配置池大小；切换模式会先关掉旧池（销毁其中空闲实例）。
     *
     * @param size 池大小；{@code null}/≤1 单例，{@code >1} 池化，{@code 0} 关闭池化
     * @throws IllegalStateException 已关闭后调用
     * @throws IllegalArgumentException 自身即实例形态下要求池化（&gt;1）
     */
    @Override
    public final synchronized void configurePool(Number size) {
        if (closed) {
            throw new IllegalStateException("客户端已关闭，不能再配置池");
        }
        int target = null == size ? MODE_SINGLETON : size.intValue();
        closePool();
        if (target <= MODE_DISABLED) {
            poolMode = MODE_DISABLED;
            log.debug("{} 关闭池化：每次借出新建实例", getClass().getSimpleName());
        } else if (target == MODE_SINGLETON) {
            poolMode = MODE_SINGLETON;
            log.debug("{} 使用单例模式", getClass().getSimpleName());
        } else {
            if (null == factory) {
                throw new IllegalArgumentException(
                        "自身即实例的客户端不支持池化（一个对象不能既当池又当池内实例）；"
                                + "请改用包装器形态 AbstractConfigPoolClient(Supplier)");
            }
            poolMode = target;
            objectPool = createPool(target);
            log.debug("{} 启用池化，上限 {}", getClass().getSimpleName(), target);
        }
    }

    @Override
    public final int getPoolSize() {
        return poolMode;
    }

    @Override
    public final ObjectPool<T> pool() {
        return objectPool;
    }

    // ------------------------------------------------------------------
    // 借还
    // ------------------------------------------------------------------

    /**
     * {@inheritDoc}
     *
     * @throws IllegalStateException 已关闭、池耗尽/超时或建连失败
     */
    @Override
    @SuppressWarnings("unchecked")
    public final T borrow() {
        if (closed) {
            throw new IllegalStateException("客户端已关闭，不能借出实例");
        }
        int mode = poolMode;
        if (mode == MODE_DISABLED) {
            return null == factory ? (T) this : createAndConfigure();
        }
        if (mode == MODE_SINGLETON) {
            if (null == factory) {
                return (T) this;
            }
            T local = singleton;
            if (null == local) {
                synchronized (this) {
                    local = singleton;
                    if (null == local) {
                        local = createAndConfigure();
                        singleton = local;
                    }
                }
            }
            return local;
        }
        ObjectPool<T> current = objectPool;
        if (null == current) {
            synchronized (this) {
                current = objectPool;
                if (null == current) {
                    current = createPool(mode);
                    objectPool = current;
                }
            }
        }
        try {
            return current.borrow();
        } catch (Exception e) {
            throw new IllegalStateException("借出客户端实例失败（池上限 " + mode + "）", e);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>单例/无池模式为空操作（实例本就共享或一次性使用，归还无意义）；
     * 池化模式归还到池。传 null 安全忽略。</p>
     */
    @Override
    public final void release(T client) {
        if (null == client) {
            return;
        }
        ObjectPool<T> current = objectPool;
        if (null != current) {
            current.returnObject(client);
        }
    }

    /**
     * 借出并自动归还。
     *
     * <p>池化模式下守卫通过 {@link ObjectPool#borrow()} + {@link #release(Client)} 归还；
     * 单例/无池模式下归还为空操作。两条路径对外都是 {@link ConfigPoolClient.Guard}，
     * 调用方写法在三种模式下完全一致，且都能直接 {@code guard.get()}。</p>
     *
     * @return 守卫，永不为 null
     */
    @Override
    public ConfigPoolClient.Guard<T> guard() {
        return new ConfigPoolClient.Guard<>(this, borrow());
    }

    /**
     * 借出，若池内实例不可用则销毁并重借一次。
     *
     * <p>用于「借到的连接已失效」这类场景（如对端已断开）：第一次借出的实例
     * 经 {@link #isUsable(Client)} 判定不可用时 {@code invalidate} 掉，再借一次。
     * 第二次仍不可用就抛异常，不再无限重试。</p>
     *
     * @return 可用实例
     * @throws IllegalStateException 重借后仍不可用
     */
    public final T borrowHealthy() {
        T client = borrow();
        if (isUsable(client)) {
            return client;
        }
        invalidate(client);
        T retry = borrow();
        if (isUsable(retry)) {
            return retry;
        }
        invalidate(retry);
        throw new IllegalStateException("池中没有可用客户端实例（已剔除失效实例并重借一次）");
    }

    /**
     * 判断借出的实例是否仍可用，默认用 {@link Client#isConnected()}。
     *
     * <p>子类若有更可靠的健康判据（如发送 PING）可覆写。</p>
     *
     * @param client 实例
     * @return true 表示可用
     */
    protected boolean isUsable(T client) {
        return null != client && client.isConnected();
    }

    /**
     * 剔除实例：池化模式下从池中移除并销毁；单例模式清空单例；无池模式直接关闭实例。
     *
     * @param client 失效实例，可为 null
     */
    public final void invalidate(T client) {
        if (null == client) {
            return;
        }
        ObjectPool<T> current = objectPool;
        if (null != current) {
            current.invalidateObject(client);
            return;
        }
        if (client == singleton) {
            synchronized (this) {
                if (client == singleton) {
                    singleton = null;
                }
            }
        }
        if (client != this) {
            closeQuietly(client);
        }
    }

    // ------------------------------------------------------------------
    // Client 契约
    // ------------------------------------------------------------------

    /**
     * {@inheritDoc}
     *
     * <p>默认按当前模式判断：池化模式看池是否还活着；单例模式看单例是否可用；
     * 无池/自身即实例形态恒 true（无握手语义）。子类自身有连接状态时应覆写。</p>
     */
    @Override
    public boolean isConnected() {
        if (closed) {
            return false;
        }
        ObjectPool<T> current = objectPool;
        if (null != current) {
            return true;
        }
        T local = singleton;
        if (null != local) {
            return isUsable(local);
        }
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>先关池（销毁空闲实例），再调 {@link #doClose()} 释放子类自有资源。幂等。</p>
     */
    @Override
    public final void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            closePool();
            singleton = null;
        }
        doClose();
    }

    /**
     * 子类释放自有资源（连接、线程、文件句柄等）。
     *
     * <p>在池已关闭之后调用一次；默认空实现。</p>
     */
    protected void doClose() {
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /**
     * 经工厂创建并按需配置实例。
     *
     * @return 新实例
     */
    @SuppressWarnings("unchecked")
    private T createAndConfigure() {
        if (null == factory) {
            return (T) this;
        }
        T instance = factory.get();
        if (null == instance) {
            throw new IllegalStateException(getClass().getSimpleName() + " 的实例工厂返回了 null");
        }
        if (null != configurator) {
            T configured = configurator.apply(instance);
            if (null != configured) {
                instance = configured;
            }
        }
        return instance;
    }

    /**
     * 按上限创建对象池。
     *
     * <p>池内实例的 {@code destroy} 会调用 {@link Client#close()}（客户端一律实现了 close），
     * 因此关池时连接会被真正释放，不会残留。</p>
     *
     * @param maxTotal 池上限
     * @return 对象池
     */
    private ObjectPool<T> createPool(int maxTotal) {
        ObjectPoolConfig config = ObjectPoolConfig.builder()
                .maxTotal(maxTotal)
                .maxIdle(maxTotal)
                .minIdle(0)
                .borrowTimeoutMillis(borrowTimeoutMillis)
                .build();
        ObjectFactory<T> objectFactory = new ObjectFactory<T>() {
            @Override
            public T create() {
                return createAndConfigure();
            }

            @Override
            public boolean validate(T obj) {
                return isUsable(obj);
            }

            @Override
            public void destroy(T obj) {
                if (null != obj && obj != AbstractConfigPoolClient.this) {
                    closeQuietly(obj);
                }
            }
        };
        return new GenericObjectPool<>(config, objectFactory);
    }

    /**
     * 关池并销毁空闲实例。
     */
    private void closePool() {
        ObjectPool<T> current = objectPool;
        objectPool = null;
        if (null != current) {
            try {
                current.close();
            } catch (Exception e) {
                log.warn("关闭 {} 的对象池失败", getClass().getSimpleName(), e);
            }
        }
    }

    /**
     * 关闭实例并吞掉异常（销毁路径不应抛）。
     *
     * @param client 实例
     */
    private void closeQuietly(T client) {
        try {
            client.close();
        } catch (Exception e) {
            log.debug("关闭池化实例失败，已忽略: {}", e.getMessage());
        }
    }
}
