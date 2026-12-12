package com.chua.common.support.network.client;

import com.chua.common.support.collection.wrap.Wraps;
import reactor.core.publisher.Mono;
import java.util.Collections;
import java.util.List;

/**
 * HTTP 客户端抽象基类，采用<b>模板方法模式（Template Method）</b>封装通用逻辑。
 *
 * <p>本类实现了 {@link HttpClient} 接口的 {@link #execute(ClientRequest)} 方法，
 * 在其周围提供了 {@link #beforeExecute(ClientRequest)} 和 {@link #afterExecute(ClientRequest)}
 * 两个扩展点。子类只需实现 {@link #doExecute(ClientRequest)} 完成底层 HTTP 通信，
 * 无需重复处理配置管理、前置/后置拦截等通用逻辑。</p>
 *
 * <p><b>拦截器支持：</b>本类内置了应用层/网络层拦截器链（洋葱模型）：
 * {@code [应用层拦截器] → [请求级拦截器] → [网络层拦截器] → doExecute() 网络调用}。
 * 子类通过 {@link #doExecute(ClientRequest)} 实现真实的网络通信，拦截器在其外层统一生效，
 * 无需子类关心链式组装逻辑。</p>
 *
 * <p><b>执行流程：</b>
 * <pre>{@code
 * execute(request)
 *   ├── 组装拦截器链（应用层 → 请求级 → 网络层 → doExecute）
 *   ├── beforeExecute(request)    ← 扩展点：日志、鉴权、参数校验
 *   ├── doExecute(request)        ← 子类实现：实际 HTTP 通信
 *   └── afterExecute(request)     ← 扩展点：资源清理、统计
 * }</pre>
 *
 * <p><b>子类实现示例：</b>
 * <pre>{@code
 * public class MyHttpClient extends AbstractHttpClient {
 *     public MyHttpClient(ClientSetting setting) {
 *         super(setting);
 *     }
 *
 *     protected ClientResponse doExecute(ClientRequest request) {
 *         // 使用 setting 中的配置（超时、代理等）发起实际 HTTP 请求
 *         // ...
 *         return response;
 *     }
 *
 *     protected void beforeExecute(ClientRequest request) {
 *         // 打印请求日志
 *         System.out.println("Request: " + request.getMethod() + " " + request.getUrl());
 *     }
 * }
 * }</pre>
 *
 * <p><b>配置管理：</b>
 * 子类可以通过 {@link #setting} 字段获取全局客户端配置
 * （超时时间、代理设置、重试策略等），无需自行管理配置参数。</p>
 *
 * @author CH
 * @since 4.0.0.42
 * @see HttpClient
 * @see ClientSetting
 * @see DefaultHttpClient
 */
public abstract class AbstractHttpClient implements HttpClient {

    /**
     * 客户端全局配置。
     *
     * <p>包含连接超时、读取超时、代理、重试等参数。
     * 子类在 {@link #doExecute(ClientRequest)} 中应使用此配置初始化底层 HTTP 客户端。
     * 如果构造时传入 null，会使用默认配置 {@link ClientSetting} 的无参构造。
     */
    protected final ClientSetting setting;

    /**
     * 应用层拦截器列表（按注册顺序执行）。
     *
     * <p>最外层，适合统一加 Token、Header、日志、请求预处理、短路 Mock/缓存等。
     * 通过 {@link #addInterceptor(HttpInterceptor)} 注册。</p>
     */
    private final List<HttpInterceptor> interceptors = Wraps.list();

    /**
     * 网络层拦截器列表（按注册顺序执行）。
     *
     * <p>紧贴网络调用，适合监控、错误码统一包装、网络层日志等。
     * 通过 {@link #addNetworkInterceptor(HttpInterceptor)} 注册。</p>
     */
    private final List<HttpInterceptor> networkInterceptors = Wraps.list();

    /**
     * 使用指定配置创建抽象 HTTP 客户端。
     *
     * @param setting 客户端全局配置，为 null 时使用默认配置（超时 30s、不重试、无代理）
     */
    protected AbstractHttpClient(ClientSetting setting) {
        this.setting = setting != null ? setting : new ClientSetting();
    }

    /**
     * 获取已注册的应用层拦截器列表。
     *
     * @return 应用层拦截器列表（只读视图）
     */
    @Override
    public List<HttpInterceptor> getInterceptors() {
        return Collections.unmodifiableList(interceptors);
    }

    /**
     * 获取已注册的网络层拦截器列表。
     *
     * @return 网络层拦截器列表（只读视图）
     */
    @Override
    public List<HttpInterceptor> getNetworkInterceptors() {
        return Collections.unmodifiableList(networkInterceptors);
    }

    /**
     * 注册应用层拦截器。
     *
     * @param interceptor 应用层拦截器，null 忽略
     * @return 当前客户端实例（链式调用）
     */
    @Override
    public HttpClient addInterceptor(HttpInterceptor interceptor) {
        if (interceptor != null) {
            interceptors.add(interceptor);
        }
        return this;
    }

    /**
     * 注册网络层拦截器。
     *
     * @param interceptor 网络层拦截器，null 忽略
     * @return 当前客户端实例（链式调用）
     */
    @Override
    public HttpClient addNetworkInterceptor(HttpInterceptor interceptor) {
        if (interceptor != null) {
            networkInterceptors.add(interceptor);
        }
        return this;
    }

    /**
     * 执行 HTTP 请求（模板方法）。
     *
     * <p>此方法是模板方法模式的核心，定义了不可变的执行流程：
     * <ol>
     *   <li>组装拦截器链：客户端应用层拦截器 → 请求级拦截器 → 客户端网络层拦截器 → 网络调用</li>
     *   <li>调用 {@link #beforeExecute(ClientRequest)} 进行前置处理</li>
     *   <li>调用子类实现的 {@link #doExecute(ClientRequest)} 发起实际请求</li>
     *   <li>在 finally 块中调用 {@link #afterExecute(ClientRequest)} 确保后置处理</li>
     * </ol>
     *
     * @param request 请求对象
     * @return 响应对象
     */
    @Override
    public ClientResponse execute(ClientRequest request) {
        return new InterceptorChain(interceptors, request.getInterceptor(), networkInterceptors,
                request, this::doExecuteWithHooks)
                .proceed(request);
    }

    /**
     * 以流式方式执行 HTTP 请求（模板方法）。
     *
     * <p>与 {@link #execute(ClientRequest)} 同口径组装拦截器链，最内层调用
     * {@link #doExecuteStreaming(ClientRequest)}；子类未覆写流式入口时回落到
     * {@link #doExecute(ClientRequest)} 的整段结果再包装为流，语义正确但不省内存。</p>
     *
     * @param request 请求对象
     * @return 含流式响应体的响应对象
     */
    @Override
    public ClientResponse executeStreaming(ClientRequest request) {
        return new InterceptorChain(interceptors, request.getInterceptor(), networkInterceptors,
                request, this::doExecuteStreamingWithHooks)
                .proceed(request);
    }

    private ClientResponse doExecuteStreamingWithHooks(ClientRequest request) {
        beforeExecute(request);
        try {
            return HttpRetrySupport.executeWithRetry(request,
                    HttpRetrySupport.resolveMaxRetries(request, setting), this::doExecuteStreaming);
        } finally {
            afterExecute(request);
        }
    }

    /**
     * 执行实际的流式 HTTP 请求，由子类按需覆写以原生流式读取响应体。
     *
     * <p>默认实现调用 {@link #doExecute(ClientRequest)} 整段执行后把响应体
     * 包装为字节流交出。</p>
     *
     * @param request 封装好的请求对象
     * @return 含流式响应体的响应对象
     */
    protected ClientResponse doExecuteStreaming(ClientRequest request) {
        ClientResponse buffered = doExecute(request);
        byte[] bytes = buffered.getBody();
        buffered.setBody(null);
        buffered.setBodyStream(new java.io.ByteArrayInputStream(bytes == null ? new byte[0] : bytes), null);
        return buffered;
    }

    /**
     * 在执行真实网络调用前后触发模板方法钩子。
     *
     * <p>由拦截器链的最内层调用：先 {@link #beforeExecute(ClientRequest)}、再
     * {@link #doExecute(ClientRequest)}、finally 中 {@link #afterExecute(ClientRequest)}。</p>
     *
     * @param request 请求对象
     * @return 响应对象
     */
    private ClientResponse doExecuteWithHooks(ClientRequest request) {
        beforeExecute(request);
        try {
            // 重试发生在最内层：仅重试网络调用本身，before/after 钩子与拦截器不重复执行
            return HttpRetrySupport.executeWithRetry(request,
                    HttpRetrySupport.resolveMaxRetries(request, setting), this::doExecute);
        } finally {
            afterExecute(request);
        }
    }

    /**
     * 执行实际的 HTTP 请求，由子类实现底层通信逻辑。
     *
     * <p>子类在此方法中调用底层 HTTP 库（如 {@link java.net.http.HttpClient}、OkHttp、Apache HttpClient5）
     * 发起实际的网络请求，并将底层响应转换为 {@link ClientResponse}。</p>
     *
     * <p>子类可以通过 {@link #setting} 获取超时、代理、重试等全局配置。
     * 当存在拦截器时，本方法由拦截器链的最内层调用。</p>
     *
     * @param request 封装好的请求对象
     * @return 响应对象
     */
    protected abstract ClientResponse doExecute(ClientRequest request);

    /**
     * 请求执行前的回调方法（扩展点）。
     *
     * <p>在 {@link #doExecute(ClientRequest)} 之前调用，子类可覆盖此方法以添加前置处理逻辑。
     * 典型用途包括：</p>
     * <ul>
     *   <li>打印请求日志（URL、方法、请求头等）</li>
     *   <li>添加全局鉴权信息（如自动注入 Token）</li>
     *   <li>校验请求参数的合法性</li>
     *   <li>请求计数和限流</li>
     * </ul>
     *
     * <p>默认实现为空方法，子类按需覆盖。</p>
     *
     * @param request 即将执行的请求对象
     */
    protected void beforeExecute(ClientRequest request) {
    }

    /**
     * 请求执行后的回调方法（扩展点）。
     *
     * <p>在 {@link #doExecute(ClientRequest)} 完成后调用（无论成功或异常），
     * 位于 finally 块中确保一定执行。子类可覆盖此方法以添加后置处理逻辑。
     * 典型用途包括：</p>
     * <ul>
     *   <li>资源清理（如关闭临时文件流）</li>
     *   <li>请求耗时统计和监控指标上报</li>
     *   <li>打印响应日志</li>
     * </ul>
     *
     * <p>默认实现为空方法，子类按需覆盖。</p>
     *
     * @param request 已执行的请求对象
     */
    protected void afterExecute(ClientRequest request) {
    }

    /**
     * 异步执行 HTTP 请求（NIO 非阻塞 + Reactor Mono）。
     *
     * <p>与 {@link #execute(ClientRequest)} 相同地组装拦截器链，在 Reactor 的
     * {@code boundedElastic} 线程上执行，支持背压和操作符链。</p>
     *
     * @param request 封装好的请求对象
     * @return 响应 Mono
     */
    @Override
    public Mono<ClientResponse> executeAsync(ClientRequest request) {
        return Mono.fromCallable(() -> execute(request))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
    }

    /**
     * 释放客户端资源。
     *
     * <p>默认实现为空，子类如有连接池或其他资源需要释放，应覆盖此方法。</p>
     */
    @Override
    public void close() {
    }
}