package com.chua.common.support.network.client;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.concurrent.collapse.CollapseBatchFunction;
import com.chua.common.support.concurrent.collapse.CollapseConfig;
import com.chua.common.support.concurrent.collapse.CollapseFlow;
import com.chua.common.support.network.http.HttpMethod;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 折叠 HTTP 客户端（装饰器）。
 *
 * <p>对底层 {@link HttpClient} 的请求执行做请求折叠：并发窗口内<b>方法为 GET 且 URL 相同</b>
 * 的请求合并为一次真实网络调用，并将响应（{@link ClientResponse}）广播给全部请求方，
 * 降低下游连接数与 I/O 次数。</p>
 *
 * <p><b>约定与限制：</b></p>
 * <ul>
 *   <li>仅折叠 GET（幂等）请求，POST/PUT/DELETE 等直接透传底层执行；</li>
 *   <li>折叠 key 为请求 URL（查询参数排序规范化后，参数顺序不同的等价 URL 也会被合并）；
 *       携带不同请求头的同 URL 请求也会被合并，
 *       因此仅适用于幂等且不依赖调用方私有头语义的场景；</li>
 *   <li>{@link ClientResponse} 的响应体为已物化的字节数组（{@code byte[]}），
 *       广播共享安全，可被多个请求方重复读取；</li>
 *   <li>未引入折叠实现模块时经 {@link CollapseFlow} 自动降级为直接执行，语义不变。</li>
 * </ul>
 *
 * @author CH
 * @since 2026/09/03
 * @see HttpClientFactory#collapse(HttpClient)
 */
public class CollapseHttpClient implements HttpClient {

    /**
     * 折叠执行器默认名称
     */
    private static final String DEFAULT_FLOW_NAME = "collapse-http";

    /**
     * 异步折叠执行线程（虚拟线程承载，避免阻塞平台线程）
     */
    private static final ExecutorService ASYNC_EXECUTOR;

    static {
        ThreadFactory factory = Thread.ofVirtual().name("collapse-http-async", 0).factory();
        // 虚拟线程执行器，由 JVM 调度，不存在平台线程/任务队列堆积导致 OOM 的风险
        ASYNC_EXECUTOR = Executors.newThreadPerTaskExecutor(factory);
    }

    /**
     * 底层 HTTP 客户端
     */
    private final HttpClient delegate;

    /**
     * 折叠门面
     */
    private final CollapseFlow<HttpCollapseTask, ClientResponse> flow;

    /**
     * 关闭时是否级联关闭底层客户端（默认 true）
     */
    private final boolean closeDelegate;

    /**
     * 构造折叠 HTTP 客户端。
     *
     * @param delegate 底层 HTTP 客户端，不可为空
     */
    public CollapseHttpClient(HttpClient delegate) {
        this(delegate, null, true);
    }

    /**
     * 构造折叠 HTTP 客户端。
     *
     * @param delegate 底层 HTTP 客户端，不可为空
     * @param config   折叠配置，可为空（使用默认配置）
     */
    public CollapseHttpClient(HttpClient delegate, CollapseConfig config) {
        this(delegate, config, true);
    }

    /**
     * 构造折叠 HTTP 客户端。
     *
     * <p>当包装的底层客户端为共享实例（如 {@link HttpClientFactory#getClient()} 全局单例）时，
     * 建议将 {@code closeDelegate} 设为 {@code false}，避免关闭折叠客户端误关底层共享实例；
     * 需要完全级联关闭时保持 {@code true}。</p>
     *
     * @param delegate      底层 HTTP 客户端，不可为空
     * @param config        折叠配置，可为空（使用默认配置）
     * @param closeDelegate 关闭时是否级联关闭底层客户端
     */
    public CollapseHttpClient(HttpClient delegate, CollapseConfig config, boolean closeDelegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null.");
        this.closeDelegate = closeDelegate;
        String name = config == null ? DEFAULT_FLOW_NAME : config.getName();
        CollapseBatchFunction<HttpCollapseTask, ClientResponse> batchFunction = tasks -> {
            HttpCollapseTask first = tasks.iterator().next();
            return delegate.execute(first.request);
        };
        this.flow = CollapseFlow.of(name, batchFunction);
        if (config != null) {
            this.flow.threshold(config.getWaitThreshold())
                    .collectingWaitTime(config.getCollectingWaitTime())
                    .virtualThread(config.isVirtualThread());
        }
    }

    @Override
    public ClientResponse execute(ClientRequest request) {
        if (HttpMethod.GET.equals(request.getMethod())) {
            try {
                return flow.execute(new HttpCollapseTask(normalizeUrl(request.getUrl()), request));
            } catch (RuntimeException e) {
                throw e;
            } catch (Throwable throwable) {
                throw new IllegalStateException("折叠 HTTP 请求执行失败: " + request.getUrl(), throwable);
            }
        }
        return delegate.execute(request);
    }

    /**
     * 以流式方式执行：折叠只合并整段响应，流式响应无法广播共享。
     *
     * <p>因此本方法不走折叠，直接委托底层客户端的流式入口，保证流的所有权唯一。</p>
     *
     * @param request 请求对象
     * @return 含流式响应体的响应对象
     * @throws RuntimeException 如果请求执行过程中发生异常
     */
    @Override
    public ClientResponse executeStreaming(ClientRequest request) {
        return delegate.executeStreaming(request);
    }

    /**
     * 规范化 URL 折叠 key：查询参数按键排序后重组，使参数顺序不同的等价 URL 可合并。
     *
     * <p>如 {@code http://a/x?b=1&a=2} 与 {@code http://a/x?a=2&b=1} 归并为同一折叠 key；
     * 无查询串的 URL 原样返回；片段（{@code #frag}）保留在查询串之后。</p>
     *
     * @param url 原始 URL
     * @return 规范化后的 URL
     */
    private static String normalizeUrl(String url) {
        if (url == null) {
            return null;
        }
        int queryIndex = url.indexOf('?');
        if (queryIndex < 0) {
            return url;
        }
        int fragmentIndex = url.indexOf('#', queryIndex);
        String base = url.substring(0, queryIndex);
        String query = fragmentIndex < 0
                ? url.substring(queryIndex + 1)
                : url.substring(queryIndex + 1, fragmentIndex);
        String fragment = fragmentIndex < 0 ? "" : url.substring(fragmentIndex);
        List<String> params = Wraps.list();
        for (String param : query.split("&")) {
            if (!param.isEmpty()) {
                params.add(param);
            }
        }
        params.sort(String::compareTo);
        return base + "?" + String.join("&", params) + fragment;
    }

    @Override
    public Mono<ClientResponse> executeAsync(ClientRequest request) {
        if (HttpMethod.GET.equals(request.getMethod())) {
            // 折叠等待在虚拟线程上执行，调用线程不被阻塞
            return Mono.fromCallable(() -> execute(request))
                    .subscribeOn(Schedulers.fromExecutorService(ASYNC_EXECUTOR));
        }
        return delegate.executeAsync(request);
    }

    /**
     * 注册应用层拦截器（委托给底层客户端）。
     *
     * @param interceptor 应用层拦截器
     * @return 当前折叠客户端实例（链式调用）
     */
    @Override
    public CollapseHttpClient addInterceptor(HttpInterceptor interceptor) {
        delegate.addInterceptor(interceptor);
        return this;
    }

    /**
     * 注册网络层拦截器（委托给底层客户端）。
     *
     * @param interceptor 网络层拦截器
     * @return 当前折叠客户端实例（链式调用）
     */
    @Override
    public CollapseHttpClient addNetworkInterceptor(HttpInterceptor interceptor) {
        delegate.addNetworkInterceptor(interceptor);
        return this;
    }

    /**
     * 获取底层客户端的应用层拦截器列表。
     *
     * @return 应用层拦截器列表
     */
    @Override
    public java.util.List<HttpInterceptor> getInterceptors() {
        return delegate.getInterceptors();
    }

    /**
     * 获取底层客户端的网络层拦截器列表。
     *
     * @return 网络层拦截器列表
     */
    @Override
    public java.util.List<HttpInterceptor> getNetworkInterceptors() {
        return delegate.getNetworkInterceptors();
    }

    /**
     * 关闭折叠客户端：始终关闭折叠执行器；是否级联关闭底层客户端由 {@code closeDelegate} 决定。
     */
    @Override
    public void close() {
        flow.close();
        if (closeDelegate) {
            delegate.close();
        }
    }

    /**
     * 折叠请求任务：以 URL 为折叠 key（equals/hashCode），携带真实请求用于执行。
     */
    private static final class HttpCollapseTask {

        /**
         * 请求 URL（折叠 key）
         */
        private final String url;

        /**
         * 真实请求对象
         */
        private final ClientRequest request;

        private HttpCollapseTask(String url, ClientRequest request) {
            this.url = url;
            this.request = request;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof HttpCollapseTask)) {
                return false;
            }
            return Objects.equals(url, ((HttpCollapseTask) obj).url);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(url);
        }
    }
}