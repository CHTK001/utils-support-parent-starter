package com.chua.common.support.network.server.filter;

import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.handler.ReactiveServerHandler;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 默认响应式过滤器链实现。
 *
 * <p>按顺序异步执行所有匹配的过滤器，最终调用目标处理器。
 * 每个 {@link ReactiveServerFilter} 通过调用 {@link ReactiveFilterChain#doFilter} 放行。</p>
 *
 * <p>过滤器执行逻辑：
 * <ol>
 *   <li>路径匹配检查：{@link ReactiveServerFilter#supportPath()} 不为空时，
 *       仅当请求路径匹配时才执行该过滤器</li>
 *   <li>执行过滤器 {@link ReactiveServerFilter#doFilter} 并等待其完成</li>
 *   <li>全部过滤器执行完毕后，调用目标处理器 {@link ServerHandler#handle}</li>
 * </ol></p>
 *
 * <p>链路监听器：若请求上挂载了 {@code _chainListeners}（由 {@link TracingServerFilter}
 * 写入），每个过滤器执行前后会回调 {@link FilterChainListener}；未挂载时只多一次请求
 * 属性读取，不产生回调开销。</p>
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
public class DefaultReactiveFilterChain implements ReactiveFilterChain {

    /**
     * 过滤器链监听器在请求上的属性键（由 {@link TracingServerFilter} 写入）。
     */
    private static final String LISTENERS_KEY = "_chainListeners";

    /**
     * 共享的「已完成」信号。
     *
     * <p>同步过滤器与同步 handler 是常态，每个请求、每一步放行都会返回一个完成态；
     * 每次 {@code CompletableFuture.completedFuture(null)} 都要新分配一个对象，
     * 实测占全部申请的 8.5%（百万级 QPS 下是纯 GC 负担）。完成态不可再变，
     * 因此全进程共享一个实例即可：调用方只做 {@code whenComplete}/{@code join}，
     * 两者都不会修改该实例。</p>
     */
    private static final CompletableFuture<Void> COMPLETED = CompletableFuture.completedFuture(null);

    /**
     * 响应式过滤器列表
     */
    private final List<ReactiveServerFilter> filters;

    /**
     * 目标处理器（过滤器链末端）
     */
    private final ServerHandler handler;

    /**
     * 当前执行索引
     */
    private int index;

    /**
     * 当前请求的链路监听器（惰性解析一次）。
     *
     * <p>链对象本身每请求新建（游标是请求级状态），因此在链实例内缓存监听器
     * 不会跨请求串扰；旧实现在每个过滤器步重复读一次请求属性，链上有 N 个
     * 过滤器就多做 N-1 次哈希查找。</p>
     */
    private List<FilterChainListener> resolvedListeners;

    /**
     * 是否已解析过链路监听器。
     */
    private boolean listenersResolved;

    /**
     * 同步过滤器放行时的下游完成信号暂存槽（每请求新建链对象，无跨请求串扰）。
     *
     * <p>{@link ServerFilterManager.StaticReactiveFilterAdapter} 把同步过滤器的
     * {@code chain.doFilter(...)} 返回的下游 stage 暂存在这里，代替每过滤器步分配一个
     * {@code AtomicReference}。volatile 写读保证「同步过滤器把放行调用挪到其它线程执行」
     * 这类少见写法下的可见性；嵌套同步过滤器按「内层先读、外层后写」的顺序互不踩踏。</p>
     */
    volatile CompletionStage<Void> downstreamStage;

    /**
     * 同步过滤器放行用的链视图（每请求仅创建一次）。
     *
     * <p>{@link ServerFilterManager.StaticReactiveFilterAdapter} 原本在每个过滤器步都
     * 新建一个 lambda 捕获本链来承接下游 stage（内置过滤器 7~8 个/请求，JFR 分配采样
     * 占 ~16%，是剩余最大的应用侧分配源）。本链的
     * {@link #doFilter(ServerRequest, ServerResponse)} 与
     * {@link ServerFilterChain#doFilter(ServerRequest, ServerResponse)} 同签名擦除冲突，
     * 无法直接实现该接口，故以方法引用预建一个每请求复用的放行视图，
     * 语义与原 lambda 完全一致：把下游完成信号写回 {@link #downstreamStage} 槽位。</p>
     */
    final ServerFilterChain syncChain;

    /**
     * 构造响应式过滤器链。
     *
     * @param filters 过滤器列表
     * @param handler 目标处理器
     */
    public DefaultReactiveFilterChain(List<ReactiveServerFilter> filters, ServerHandler handler) {
        this(filters, handler, false);
    }

    /**
     * 用「已完成去重」的过滤器列表构造链，不再重复执行 {@link #dedupe}。
     *
     * <p>供 {@link ServerFilterManager#buildReactiveChain(ServerHandler)} 使用：
     * 去重结果只依赖过滤器列表本身，由管理器按代缓存；链对象因游标 {@code index}
     * 是请求级状态仍需每请求新建，但可零成本复用按代缓存的去重结果，
     * 省去每请求一次的 {@code IdentityHashMap} + {@code ArrayList} 分配与 N 次插入。</p>
     *
     * @param preDedupedFilters 已去重的过滤器列表
     * @param handler           目标处理器
     * @return 过滤器链
     */
    static DefaultReactiveFilterChain ofPrecomputed(List<ReactiveServerFilter> preDedupedFilters,
                                                    ServerHandler handler) {
        return new DefaultReactiveFilterChain(preDedupedFilters, handler, true);
    }

    /**
     * 内部统一构造入口。
     *
     * @param filters    过滤器列表
     * @param handler    目标处理器
     * @param preDeduped true 表示 {@code filters} 已去重，直接持有引用
     */
    private DefaultReactiveFilterChain(List<ReactiveServerFilter> filters, ServerHandler handler,
                                       boolean preDeduped) {
        this.filters = preDeduped ? filters : dedupe(filters);
        this.handler = handler;
        this.index = 0;
        this.syncChain = this::passToDownstream;
    }

    /**
     * 同步过滤器的放行入口：推进链游标并把下游完成信号写回槽位。
     *
     * <p>与适配器原先每过滤器步新建的 lambda 逐语义一致：同步过滤器不放行时本方法
     * 不会被调用，{@link #downstreamStage} 保持 null，适配器据此返回共享完成信号；
     * 嵌套同步过滤器仍按「内层先写、外层覆盖」的顺序互不踩踏。</p>
     */
    private void passToDownstream(ServerRequest request, ServerResponse response) {
        this.downstreamStage = this.doFilter(request, response);
    }

    /**
     * 按底层过滤器实例去重，保证一次请求里同一过滤器只执行一次。
     *
     * <p>{@link ServerFilterManager#getMergedReactiveFilters()} 为了让静态链与响应式链
     * 各自可用，会让双接口过滤器同时出现「静态包装面」与「原始响应式面」。同一条链里
     * 执行两遍是有害的：有状态过滤器（并发预算、限流）会算错。去重保留先出现的那份
     * （合并列表先放静态包装面），这样 handler 仍在调用线程内同步完成，NIO 内联快路径
     * 不会出现「响应先以 200 空体写出、handler 之后才跑」。包内共享：
     * {@link ServerFilterManager} 按代缓存去重结果时复用同一算法。</p>
     *
     * @param filters 原始过滤器列表
     * @return 去重后的列表
     */
    static List<ReactiveServerFilter> dedupe(List<ReactiveServerFilter> filters) {
        if (CollectionUtils.isEmpty(filters)) {
            return List.of();
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<ReactiveServerFilter> result = new ArrayList<>(filters.size());
        for (ReactiveServerFilter filter : filters) {
            Object key = filter instanceof ServerFilterManager.StaticReactiveFilterAdapter adapter
                    ? adapter.delegate() : filter;
            if (seen.add(key)) {
                result.add(filter);
            }
        }
        return result;
    }

    /**
     * Do过滤
     */
    @Override
    public CompletionStage<Void> doFilter(ServerRequest request, ServerResponse response) {
        // 全部过滤器已执行完，调用目标处理器
        if (index >= filters.size()) {
            if (handler != null && !response.isEnded()) {
                try {
                    if (handler instanceof ReactiveServerHandler reactive) {
                        return reactive.handleReactive(request, response);
                    }
                    // 同步执行：避免与 whenComplete 竞争导致 404 状态丢失
                    handler.handle(request, response);
                    return COMPLETED;
                } catch (Exception e) {
                    log.warn("响应式处理器执行异常: {}", e.getMessage(), e);
                    if (!response.isEnded()) {
                        try {
                            response.sendError(500, "Internal Server Error");
                        } catch (Exception ex) {
                            log.warn("发送 500 错误失败: {}", ex.getMessage(), ex);
                        }
                    }
                }
            }
            return COMPLETED;
        }

        ReactiveServerFilter filter = filters.get(index++);

        // 契约：过滤器停用后必须被跳过。
        //
        // 静态适配器（内置/手动注册的同步过滤器都是这一形态）在装配期就已判定过
        // “底层是否覆写了 isEnabled/supportPath”。未覆写时结果恒为 true/null，
        // 直接取常量，不再每请求走 adapter.isEnabled() → delegate.isEnabled()
        // 与 adapter.supportPath() → delegate.supportPath() 两层虚调用。
        boolean enabled;
        String path;
        if (filter instanceof ServerFilterManager.StaticReactiveFilterAdapter adapter) {
            enabled = !adapter.hasDynamicEnabled() || adapter.delegate().isEnabled();
            path = adapter.hasDynamicSupportPath() ? adapter.delegate().supportPath() : null;
        } else {
            enabled = !(filter instanceof ServerFilter syncFilter) || syncFilter.isEnabled();
            path = filter.supportPath();
        }

        // 路径匹配检查：Endpoint Filter 仅在路径匹配时执行
        if (!enabled || (path != null && !matchPath(path, request.getPath()))) {
            // 过滤器被停用或路径不匹配，跳过此 filter 继续下一个
            if (response.isEnded()) {
                return COMPLETED;
            }
            return doFilter(request, response);
        }

        try {
            List<FilterChainListener> listeners = listeners(request);
            long start = listeners != null ? System.nanoTime() : 0L;
            if (listeners != null) {
                notifyBefore(listeners, filter, request, response);
            }
            try {
                CompletionStage<Void> stage = filter.doFilter(request, response, this);
                if (stage == null) {
                    return COMPLETED;
                }
                return stage;
            } finally {
                if (listeners != null) {
                    notifyAfter(listeners, filter, System.nanoTime() - start, request, response);
                }
            }
        } catch (Exception e) {
            log.warn("响应式过滤器执行异常: {}", filter.getClass().getSimpleName(), e);
            if (!response.isEnded()) {
                try {
                    response.sendError(500, "Internal Server Error");
                } catch (Exception ex) {
                    log.warn("发送 500 错误失败: {}", ex.getMessage(), ex);
                }
            }
            return COMPLETED;
        }
    }

    /**
     * 读取当前请求挂载的链路监听器（每条链只解析一次）。
     *
     * <p>无监听器时返回 null：未开启链路追踪的请求在下游不会产生任何额外回调开销，
     * 只多一次请求属性读取。</p>
     *
     * @param request 当前请求
     * @return 监听器列表，未挂载时返回 null
     */
    private List<FilterChainListener> listeners(ServerRequest request) {
        if (!listenersResolved) {
            listenersResolved = true;
            resolvedListeners = listenersOf(request);
        }
        return resolvedListeners;
    }

    /**
     * 从请求属性解析链路监听器。
     *
     * @param request 当前请求
     * @return 监听器列表，未挂载时返回 null
     */
    @SuppressWarnings("unchecked")
    private static List<FilterChainListener> listenersOf(ServerRequest request) {
        Object value = request.getAttribute(LISTENERS_KEY);
        if (value instanceof List<?>) {
            return (List<FilterChainListener>) value;
        }
        return null;
    }

    /**
     * 通知 filter 执行前。
     *
     * @param listeners 监听器列表
     * @param filter    将要执行的 filter
     * @param request   当前请求
     * @param response  当前响应
     */
    private static void notifyBefore(List<FilterChainListener> listeners, ReactiveServerFilter filter,
                                     ServerRequest request, ServerResponse response) {
        // 链上的静态过滤器都被 ServerFilterManager 包成 StaticReactiveFilterAdapter(同时实现
        // ServerFilter)，原生响应式过滤器不参与回调：监听器契约以 ServerFilter 为标识。
        if (!(filter instanceof ServerFilter syncFilter)) {
            return;
        }
        for (FilterChainListener listener : listeners) {
            try {
                listener.beforeFilter(syncFilter, request, response);
            } catch (Exception ignored) {
                // 监听器异常与请求处理无关，忽略
            }
        }
    }

    /**
     * 通知 filter 执行后。
     *
     * @param listeners 监听器列表
     * @param filter    已执行的 filter
     * @param elapsed   执行耗时（纳秒）
     * @param request   当前请求
     * @param response  当前响应
     */
    private static void notifyAfter(List<FilterChainListener> listeners, ReactiveServerFilter filter, long elapsed,
                                    ServerRequest request, ServerResponse response) {
        if (!(filter instanceof ServerFilter syncFilter)) {
            return;
        }
        for (FilterChainListener listener : listeners) {
            try {
                listener.afterFilter(syncFilter, elapsed, request, response);
            } catch (Exception ignored) {
                // 同上
            }
        }
    }

    /**
     * 路径匹配。
     *
     * <p>支持精确匹配、前缀匹配和单级匹配。</p>
     *
     * @param pattern     过滤器绑定的路径模式
     * @param requestPath 请求路径
     * @return 匹配返回 true
     */
    private boolean matchPath(String pattern, String requestPath) {
        if (requestPath == null) {
            return false;
        }
        if (pattern.equals(requestPath)) {
            return true;
        }
        if (pattern.endsWith("/**")) {
            String base = pattern.substring(0, pattern.length() - 3);
            return requestPath.startsWith(base);
        }
        if (pattern.endsWith("/*")) {
            String base = pattern.substring(0, pattern.length() - 2);
            return requestPath.startsWith(base) && requestPath.indexOf('/', base.length()) < 0;
        }
        int patternLen = pattern.length();
        return requestPath.length() > patternLen
                && requestPath.charAt(patternLen) == '/'
                && requestPath.startsWith(pattern);
    }
}