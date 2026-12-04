package com.chua.common.support.network.server.filter;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 服务器过滤器管理器。
 *
 * <p>统一管理静态过滤器（手动注册）、动态过滤器（SPI 发现）、IOC 过滤器，
 * 按协议类型过滤并按 order 排序后构建 {@link ServerFilterChain}。
 *
 * <h2>过滤器来源优先级</h2>
 * <ol>
 *   <li>静态 — 通过 {@link #addFilter(ServerFilter)} 手动注册</li>
 *   <li>IOC — 从 ObjectContext 扫描</li>
 *   <li>SPI — 通过 ServiceProvider 自动发现</li>
 * </ol>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
 * manager.addFilter(new CorsServerFilter());
 *
 * ServerFilterChain chain = manager.buildChain(serverHandler);
 * chain.doFilter(request, response);
 * }</pre>
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
public class ServerFilterManager {

    /**
     * 关联的服务器协议类型，只匹配该协议的 Filter。
     */
    private final ProtocolType protocolType;

    /**
     * 静态过滤器列表，通过 addFilter/removeFilter 手动管理。
     */
    private final List<ServerFilter> staticFilters = new CopyOnWriteArrayList<>();

    /**
     * 合并后的过滤器列表缓存。
     */
    private volatile List<ServerFilter> mergedCache;
    private volatile List<ReactiveServerFilter> mergedReactiveCache;

    /**
     * 去重后的响应式过滤器列表缓存。
     *
     * <p>与 {@link #mergedReactiveCache} 同代失效：仅在过滤器列表变化（dirty）时重算。
     * 供 {@link #buildReactiveChain(ServerHandler)} 复用，避免每请求重复去重。</p>
     */
    private volatile List<ReactiveServerFilter> dedupedReactiveCache;

    /**
     * 缓存失效标记。
     */
    private volatile boolean dirty = true;

    /**
     * 创建 ServerFilterManager 实例
     * @param protocolType protocolType
     */
    public ServerFilterManager(ProtocolType protocolType) {
        this.protocolType = protocolType;
    }

    // ==================== 静态过滤器管理 ====================

    /**
     * 添加静态过滤器。
     *
     * @param filter 过滤器
     */
    public void addFilter(ServerFilter filter) {
        if (filter != null && filter.supportProtocol(protocolType)) {
            staticFilters.add(filter);
            dirty = true;
        }
    }

    /**
     * 移除静态过滤器。
     *
     * @param filter 过滤器
     */
    public void removeFilter(ServerFilter filter) {
        if (filter != null) {
            staticFilters.remove(filter);
            dirty = true;
        }
    }

    /**
     * 获取静态过滤器列表的副本。
     *
     * @return 静态过滤器列表
     */
    public List<ServerFilter> getStaticFilters() {
        return Wraps.list(staticFilters);
    }

    // ==================== SPI 动态过滤器 ====================

    /**
     * 从 SPI 发现并添加动态过滤器。
     *
     * <p>与 staticFilters 合并，去重。通常由 OSGI reload 触发。
     */
    public void refreshSpiFilters() {
        ServiceProvider.of(ServerFilter.class).forEach((name, filter) -> {
            if (filter.isEnabled() && filter.supportProtocol(protocolType) && !staticFilters.contains(filter)) {
                staticFilters.add(filter);
            }
        });
        dirty = true;
    }

    // ==================== IOC 过滤器 ====================

    /**
     * 从 IOC 容器注入过滤器。
     *
     * @param filters IOC 中的过滤器 Map
     */
    public void addIocFilters(Map<String, ServerFilter> filters) {
        if (filters != null) {
            for (ServerFilter filter : filters.values()) {
                if (filter.isEnabled() && filter.supportProtocol(protocolType) && !staticFilters.contains(filter)) {
                    staticFilters.add(filter);
                }
            }
            dirty = true;
        }
    }

    // ==================== 合并与链构建 ====================

    /**
     * 获取合并后的过滤器列表（静态 + SPI + IOC），按 order 升序排列。
     *
     * <p>结果缓存，仅在 dirty 时重新计算。
     *
     * @return 合并并排序后的过滤器列表
     */
    public List<ServerFilter> getMergedFilters() {
        if (!dirty && mergedCache != null) {
            return mergedCache;
        }
        List<ServerFilter> result = Wraps.list(staticFilters);
        result.sort(Comparator.comparingInt(ServerFilter::getOrder));
        mergedCache = result;
        dirty = false;
        return result;
    }

    /**
     * 构建过滤器链。
     *
     * @param handler   最终处理器，链结束时调用
     * @param listeners 过滤器链监听器列表，可为 null
     * @return 过滤器链
     */
    public ServerFilterChain buildChain(ServerHandler handler, List<FilterChainListener> listeners) {
        return new DefaultServerFilterChain(getMergedFilters(), handler, listeners);
    }

    /**
     * 构建过滤器链。
     *
     * @param handler 最终处理器，链结束时调用
     * @return 过滤器链
     */
    public ServerFilterChain buildChain(ServerHandler handler) {
        return new DefaultServerFilterChain(getMergedFilters(), handler, null);
    }

    /**
     * 构建过滤器链（无最终处理器）。
     *
     * @return 过滤器链
     */
    public ServerFilterChain buildChain() {
        return new DefaultServerFilterChain(getMergedFilters(), null, null);
    }

    // ==================== 生命周期 ====================

    /**
     * 初始化所有静态过滤器。
     *
     * @param config 初始化配置
     */
    public void initFilters(ServerFilterConfig config) {
        List<ServerFilter> initialized = Wraps.list();
        for (ServerFilter filter : staticFilters) {
            try {
                filter.init(config);
                initialized.add(filter);
            } catch (Exception e) {
                for (ServerFilter initializedFilter : initialized) {
                    try {
                        initializedFilter.destroy();
                    } catch (Exception destroyException) {
                        // 初始化失败时优先保留原始异常，销毁异常不改变失败结果。
                    }
                }
                throw new IllegalStateException("服务器过滤器初始化失败: " + filter.getFilterId(), e);
            }
        }
    }

    /**
     * 销毁所有静态过滤器。
     */
    public void destroyFilters() {
        for (ServerFilter filter : staticFilters) {
            try {
                filter.destroy();
            } catch (Exception e) {
                log.warn("服务器过滤器销毁失败: {}, {}", filter.getFilterId(), e.getMessage(), e);
            }
        }
    }

    // ==================== 响应式过滤器 ====================

    /**
     * 响应式过滤器列表。
     */
    private final List<ReactiveServerFilter> reactiveFilters = new CopyOnWriteArrayList<>();

    /**
     * 添加响应式过滤器。
     *
     * @param filter 响应式过滤器
     */
    public void addReactiveFilter(ReactiveServerFilter filter) {
        if (filter != null && !reactiveFilters.contains(filter)) {
            reactiveFilters.add(filter);
            dirty = true;
        }
    }

    /**
     * 移除响应式过滤器。
     *
     * @param filter 响应式过滤器
     */
    public void removeReactiveFilter(ReactiveServerFilter filter) {
        if (filter != null) {
            reactiveFilters.remove(filter);
            dirty = true;
        }
    }

    /**
     * 获取合并后（静态 + 响应式）的过滤器列表，按 order 升序排列。
     *
     * <p>静态 {@link ServerFilter} 会通过 {@link #wrapStatic(ServerFilter)} 适配为
     * 响应式过滤器后一并参与链路，保证 {@code addFilter} 注册的同步过滤器生效。</p>
     *
     * <p>结果按 {@code dirty} 标记缓存：{@link #addFilter}/{@link #removeFilter}
     * 以及动态过滤器增删都会置 dirty 为 {@code true}；下次读取后重新构建并复位。</p>
     *
     * @return 合并后的响应式过滤器列表
     */
    public List<ReactiveServerFilter> getMergedReactiveFilters() {
        List<ReactiveServerFilter> cached = mergedReactiveCache;
        if (!dirty && cached != null) {
            return cached;
        }
        List<ReactiveServerFilter> result = Wraps.list(reactiveFilters.size() + staticFilters.size());
        for (ServerFilter filter : staticFilters) {
            if (filter != null) {
                result.add(wrapStatic(filter));
            }
        }
        result.addAll(reactiveFilters);
        result.sort(Comparator.comparingInt(ReactiveServerFilter::getOrder));
        mergedReactiveCache = Collections.unmodifiableList(Wraps.list(result));
        dedupedReactiveCache = Collections.unmodifiableList(DefaultReactiveFilterChain.dedupe(mergedReactiveCache));
        dirty = false;
        return mergedReactiveCache;
    }

    /**
     * 获取去重后的响应式过滤器列表（按代缓存，仅在过滤器列表变化时重算）。
     *
     * <p>去重语义与 {@link DefaultReactiveFilterChain} 的构造去重完全一致
     * （按底层过滤器实例去重、保留先出现的一份）。结果不可变。</p>
     *
     * @return 去重后的响应式过滤器列表
     */
    public List<ReactiveServerFilter> getDedupedReactiveFilters() {
        List<ReactiveServerFilter> cached = dedupedReactiveCache;
        if (!dirty && cached != null) {
            return cached;
        }
        getMergedReactiveFilters();
        return dedupedReactiveCache;
    }

    /**
     * 构建响应式过滤器链。
     *
     * <p>去重结果按代缓存（见 {@link #getDedupedReactiveFilters()}），
     * 链对象本身仍每请求新建——其游标是请求级状态，不可复用。</p>
     *
     * @param handler 链末端处理器
     * @return 响应式过滤器链
     */
    public DefaultReactiveFilterChain buildReactiveChain(ServerHandler handler) {
        return DefaultReactiveFilterChain.ofPrecomputed(getDedupedReactiveFilters(), handler);
    }

    /**
     * 将同步过滤器包装为响应式过滤器。
     *
     * <p>包装后在同步 {@code doFilter} 内部调用 {@code chain.doFilter(...)}，
     * 并将完成信号包装为 {@link CompletableFuture#completedFuture(Object)}；
     * 同步过滤器抛出的异常经失败阶段向上传播。</p>
     *
     * @param filter 待包装的同步过滤器
     * @return 响应式过滤器实例
     */
    private static ReactiveServerFilter wrapStatic(ServerFilter filter) {
        return new StaticReactiveFilterAdapter(filter);
    }

    /**
     * 同步过滤器 → 响应式过滤链的适配器。
     *
     * <p>刻意同时实现 {@link ServerFilter}：响应式链只有在过滤器是 {@code ServerFilter}
     * 时才能读到 {@link ServerFilter#isEnabled()} 并据此跳过。若只包成纯
     * {@link ReactiveServerFilter}，服务管理「过滤器热启停」把实例置为停用后，
     * 响应式链无法感知，停用将永远不生效。</p>
     */
    static final class StaticReactiveFilterAdapter implements ReactiveServerFilter, ServerFilter {

        /**
         * 共享的「已完成」信号：同步过滤器是常态，每一步放行都要返回完成态，
         * 每请求新分配一个 {@link CompletableFuture} 纯属浪费（实测占全部申请的 8.5%）。
         */
        private static final CompletableFuture<Void> COMPLETED = CompletableFuture.completedFuture(null);

        /**
         * 被适配的同步过滤器
         */
        private final ServerFilter delegate;

        /**
         * 底层过滤器是否覆写了 {@code isEnabled()}（如支持热启停的过滤器）。
         * 未覆写时接口默认恒返回 true，可直接短路，免去热路径双层虚调用。
         */
        private final boolean dynamicEnabled;

        /**
         * 底层过滤器是否覆写了 {@code supportPath()}。
         * 未覆写时接口默认恒返回 null（Access Filter），可直接短路。
         */
        private final boolean dynamicSupportPath;

        /**
         * Static Reactive Filter Adapter
         * @param delegate 参数
         * @return 返回值
        */
        StaticReactiveFilterAdapter(ServerFilter delegate) {
            this.delegate = delegate;
            this.dynamicEnabled = overridesInterfaceDefault(delegate.getClass(), "isEnabled");
            this.dynamicSupportPath = overridesInterfaceDefault(delegate.getClass(), "supportPath");
        }

        /**
         * 判断过滤器类型是否覆写了 {@link ServerFilter} 的某个 default 方法。
         *
         * <p>链路每请求都会调用 {@code isEnabled()}/{@code supportPath()}；
         * 未覆写时结果恒定（true/null），包装时反射判定一次并缓存该事实，
         * 即可把逐请求的双层虚调用折叠为常量，热路径不再反射。</p>
         *
         * @param type 过滤器实现类型
         * @param name 方法名
         * @return true 表示已覆写，需逐次透传
         */
        private static boolean overridesInterfaceDefault(Class<?> type, String name) {
            try {
                return type.getMethod(name).getDeclaringClass() != ServerFilter.class;
            } catch (NoSuchMethodException e) {
                return true; // 防御:取不到方法按动态处理,保持透传语义
            }
        }

        /**
         * 取被包装的同步过滤器（用于执行链按实例去重）。
         *
         * @return 底层过滤器
         */
        ServerFilter delegate() {
            return delegate;
        }

        /**
         * 底层过滤器是否覆写了 {@code isEnabled()}。
         *
         * <p>供执行链直接判定：未覆写时热路径无需再调 {@link #isEnabled()}，
         * 直接按恒启用处理，省去一层适配器虚调用。</p>
         *
         * @return true 表示启用状态是动态的，需逐请求询问底层
         */
        boolean hasDynamicEnabled() {
            return dynamicEnabled;
        }

        /**
         * 底层过滤器是否覆写了 {@code supportPath()}。
         *
         * <p>供执行链直接判定：未覆写时绑定路径恒为 null，无需再调
         * {@link #supportPath()}。</p>
         *
         * @return true 表示绑定路径是动态的，需逐请求询问底层
         */
        boolean hasDynamicSupportPath() {
            return dynamicSupportPath;
        }

        @Override
        public CompletionStage<Void> doFilter(ServerRequest request, ServerResponse response,
                                              ReactiveFilterChain chain) {
            // 快路径：下游 stage 直接暂存在每请求新建的链对象上，免去每过滤器步一次
            // AtomicReference 分配（内置过滤器 6+ 个，十万级 RPS 下是可测的 GC 负担）；
            // 放行视图用链上预建的 syncChain 方法引用，免去每过滤器步一次 lambda 分配。
            if (chain instanceof DefaultReactiveFilterChain defaultChain) {
                try {
                    defaultChain.downstreamStage = null;
                    delegate.doFilter(request, response, defaultChain.syncChain);
                    CompletionStage<Void> pending = defaultChain.downstreamStage;
                    return pending != null ? pending : COMPLETED;
                } catch (Exception e) {
                    return failed(e);
                }
            }
            try {
                // 同步过滤器经 chain::doFilter 放行时，下游响应式过滤器返回的未完成
                // stage 绝不能丢弃：丢弃会让调用方误以为请求已同步完成，在 handler
                // 真正执行前就把响应按默认 200 空体收尾（排队/异步过滤器全部失效）。
                // 用引用容器把下游 stage 带回；原子引用保证「同步过滤器把放行调用
                // 挪到其它线程执行」这类少见写法下的可见性。
                var downstream = new AtomicReference<CompletionStage<Void>>();
                delegate.doFilter(request, response,
                        (req, resp) -> downstream.set(chain.doFilter(req, resp)));
                CompletionStage<Void> pending = downstream.get();
                return pending != null ? pending : COMPLETED;
            } catch (Exception e) {
                return failed(e);
            }
        }

        /**
         * 构造携带异常的失败完成信号。
         *
         * @param e 同步过滤器抛出的异常
         * @return 失败阶段
         */
        private static CompletableFuture<Void> failed(Exception e) {
            CompletableFuture<Void> failed = new CompletableFuture<>();
            failed.completeExceptionally(e);
            return failed;
        }

        @Override
        public void doFilter(ServerRequest request, ServerResponse response, ServerFilterChain chain) throws Exception {
            delegate.doFilter(request, response, chain);
        }

        /**
         * 两个接口都提供 getOrder() 默认实现，同时实现必须显式覆写。
         *
         * @return 执行顺序
         */
        @Override
        public int getOrder() {
            return delegate.getOrder();
        }

        /**
         * 两个接口都提供 supportPath() 默认实现，同时实现必须显式覆写。
         *
         * @return 绑定路径
         */
        @Override
        public String supportPath() {
            // 未覆写 supportPath 的过滤器是 Access Filter（恒 null），直接短路。
            return dynamicSupportPath ? delegate.supportPath() : null;
        }

        @Override
        public boolean isEnabled() {
            // 透传底层同步过滤器的启用标志：服务管理「过滤器热启停」改的就是它。
            // 未覆写 isEnabled 的过滤器恒启用，直接短路，免热路径双层虚调用。
            return dynamicEnabled ? delegate.isEnabled() : true;
        }

        @Override
        public String getFilterId() {
            return delegate.getFilterId();
        }
    }

    // ==================== 清空与替换 ====================

    /**
     * 清空所有过滤器。
     */
    public void clear() {
        staticFilters.clear();
        reactiveFilters.clear();
        mergedCache = null;
        mergedReactiveCache = null;
        dedupedReactiveCache = null;
        dirty = true;
    }

    /**
     * 替换全部过滤器列表。
     *
     * <p>用于动态更新全部过滤器（如 OSGI 模块安装/卸载后整体替换）。
     *
     * @param filters 新的过滤器列表
     */
    public void setFilters(List<ServerFilter> filters) {
        staticFilters.clear();
        if (filters != null) {
            for (ServerFilter filter : filters) {
                if (filter != null && filter.supportProtocol(protocolType)) {
                    staticFilters.add(filter);
                }
            }
        }
        dirty = true;
    }
}
