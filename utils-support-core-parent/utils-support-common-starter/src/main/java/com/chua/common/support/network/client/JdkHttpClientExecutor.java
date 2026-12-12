package com.chua.common.support.network.client;

import com.chua.common.support.network.client.spi.HttpClientExecutor;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.spi.annotations.Spi;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import reactor.core.publisher.Mono;

/**
 * JDK 内置 {@link java.net.http.HttpClient} 的执行器实现。
 *
 * <p>使用 Java 11+ 标准库中的 {@link java.net.http.HttpClient} 作为底层 HTTP 引擎，
 * 无需引入任何第三方依赖即可完成 HTTP 请求。作为 {@link HttpClientFactory} 的默认回退执行器，
 * 在 OkHttp / HttpClient5 等外部依赖缺失时始终可用。</p>
 *
 * <p><b>特性说明：</b></p>
 * <ul>
 *   <li><b>HTTP/2 支持</b> — JDK HttpClient 默认支持 HTTP/2 协议</li>
 *   <li><b>自动重定向</b> — 默认跟随 3xx 重定向（{@link HttpClient.Redirect#NORMAL}）</li>
 *   <li><b>请求体类型支持</b> — 支持 {@link String}、{@code byte[]} 及任意 Java 对象</li>
 *   <li><b>响应处理</b> — 将底层响应统一封装为 {@link ClientResponse}</li>
 *   <li><b>线程安全</b> — 内部 {@link HttpClient} 实例是线程安全的，可全局共享</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 * @see HttpClientExecutor
 * @see HttpClientFactory
 */
@Spi("jdk")
public class JdkHttpClientExecutor implements HttpClientExecutor {

    /** 默认连接超时，单位毫秒。 */
    private static final long DEFAULT_CONNECT_TIMEOUT = 30000L;

    /** 执行器长期保留的自定义配置数。 */
    private static final int MAX_CUSTOM_CLIENTS = 16;

    /**
     * 字节数组响应体 handler（无状态，同步/异步所有请求共享，免去每请求新建）
     */
    private static final HttpResponse.BodyHandler<byte[]> BYTE_ARRAY_HANDLER =
            HttpResponse.BodyHandlers.ofByteArray();

    /**
     * JDK 内置 HTTP 客户端实例（跟随重定向）。
     *
     * <p>配置了自动跟随标准重定向（NORMAL 模式：跟随 HTTP→HTTP 和 HTTPS→HTTPS 的重定向，
     * 但不跟随 HTTPS→HTTP 的协议降级重定向）。客户端实例是线程安全的，可被多个请求共享。</p>
     */
    private final HttpClient redirectClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    /**
     * JDK 内置 HTTP 客户端实例（不跟随重定向）。
     *
     * <p>配置为从不跟随重定向（NEVER 模式）。当请求设置了自定义重定向处理器
     * 或显式禁用了自动跟随重定向时使用此客户端，以便执行器收到原始的 3xx 响应。</p>
     */
    private final HttpClient noRedirectClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    /** 默认配置的共享归还句柄，避免热路径重复分配。 */
    private final ClientLease redirectLease = new ClientLease(redirectClient, false);

    /** 不跟随重定向配置的共享归还句柄。 */
    private final ClientLease noRedirectLease = new ClientLease(noRedirectClient, false);

    /**
     * 自定义配置客户端缓存（代理、连接超时与重定向差异）。
     *
     * <p>旧实现每次遇到自定义配置都 {@code HttpClient.newBuilder().build()}，
     * 而 JDK HttpClient 实例各自持有内部连接池、互不共享，导致这类请求每次
     * 都要重新 TCP/TLS 握手，高 QPS 下开销显著。改为按配置键缓存客户端实例
     * （JDK HttpClient 线程安全、内部自带连接池，可全局复用）；上限 16 个。
     * 达到上限后仅对新配置使用请求结束即关闭的临时客户端，保留已有热连接池。
     * JDK 不支持请求级空闲保活时长，因此该字段不参与缓存键，也不修改全局系统属性。</p>
     */
    private final Map<ClientKey, ClientLease> customClients = new ConcurrentHashMap<>();

    /** 关闭后拒绝取得新客户端。 */
    private volatile boolean closed;

    /** 实际可由 JDK 客户端消费的不可变配置。 */
    private record ClientKey(String proxyHost, int proxyPort, long connectTimeout, boolean followRedirects) {
    }

    /** 临时客户端由单次请求归还；缓存客户端随执行器统一关闭。 */
    private record ClientLease(HttpClient client, boolean temporary) implements AutoCloseable {
        @Override
        public void close() {
            if (temporary) {
                client.shutdown();
            }
        }
    }

    /**
     * 根据请求配置创建或选择对应的 JDK HttpClient 实例。
     *
     * <p>如果请求设置了代理或非默认连接超时，则按配置键从 {@link #customClients}
     * 取缓存实例（未命中才新建）；否则使用预先创建的两个缓存实例
     * （redirectClient / noRedirectClient）。</p>
     *
     * @param request 请求对象，包含代理和重定向配置
     * @return 适合当前请求的 JDK HttpClient 实例
     */
    private ClientLease resolveHttpClient(ClientRequest request) {
        if (closed) {
            throw new IllegalStateException("HTTP executor is closed");
        }
        String proxyHost = request.getProxyHost() == null ? "" : request.getProxyHost();
        boolean needsCustomClient = !proxyHost.isEmpty()
                || request.getConnectTimeout() != DEFAULT_CONNECT_TIMEOUT;
        if (!needsCustomClient) {
            return request.isFollowRedirects() ? redirectLease : noRedirectLease;
        }
        ClientKey key = new ClientKey(proxyHost, proxyHost.isEmpty() ? 0 : request.getProxyPort(),
                request.getConnectTimeout(), request.isFollowRedirects());
        ClientLease cached = customClients.get(key);
        if (cached != null) {
            return cached;
        }
        synchronized (customClients) {
            if (closed) {
                throw new IllegalStateException("HTTP executor is closed");
            }
            cached = customClients.get(key);
            if (cached != null) {
                return cached;
            }
            HttpClient.Builder builder = HttpClient.newBuilder()
                    .followRedirects(key.followRedirects() ? HttpClient.Redirect.NORMAL : HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofMillis(key.connectTimeout()));
            if (!key.proxyHost().isEmpty()) {
                builder.proxy(ProxySelector.of(
                        new InetSocketAddress(key.proxyHost(), key.proxyPort())));
            }
            boolean temporary = customClients.size() >= MAX_CUSTOM_CLIENTS;
            ClientLease lease = new ClientLease(builder.build(), temporary);
            if (!temporary) {
                customClients.put(key, lease);
            }
            return lease;
        }
    }

    /**
     * 执行 HTTP 请求。
     *
     * <p>将 {@link ClientRequest} 转换为 JDK 内置的 {@link HttpRequest} 并发送。
     * 执行流程如下：</p>
     * <ol>
     *   <li><b>构建请求</b> — 设置 URI、超时时间</li>
     *   <li><b>设置请求头</b> — 遍历 {@link ClientRequest#getHeaders()} 逐条添加</li>
     *   <li><b>设置方法和体</b> — 根据 HTTP 方法选择对应的 BodyPublisher</li>
     *   <li><b>选择客户端</b> — 根据代理和重定向配置选择或创建 HttpClient</li>
     *   <li><b>发送请求</b> — 同步发送，等待响应</li>
     *   <li><b>封装响应</b> — 将 JDK 响应转换为统一的 {@link ClientResponse}</li>
     * </ol>
     *
     * @param request 封装好的请求对象
     * @return 响应对象 {@link ClientResponse}
     * @throws Exception 网络异常、超时、URI 格式错误等
     */
    @Override
    public ClientResponse execute(com.chua.common.support.network.client.ClientRequest request) throws Exception {
        HttpResponse<byte[]> response;
        try (ClientLease lease = resolveHttpClient(request)) {
            response = lease.client().send(toHttpRequest(request), BYTE_ARRAY_HANDLER);
        }
        return toClientResponse(request, response, response.body());
    }

    /**
     * 以流式方式执行 HTTP 请求：收到响应头即返回，响应体以流交出。
     *
     * <p>响应体流关闭时同时归还客户端租约（临时客户端随之关闭、缓存客户端
     * 保留在池中待复用）；响应头已到但发送失败时同样归还租约，不泄漏连接。</p>
     *
     * @param request 封装好的请求对象
     * @return 含状态码、响应头与流式响应体的响应对象
     * @throws Exception 网络异常、超时、URI 格式错误等
     */
    @Override
    public ClientResponse executeStreaming(com.chua.common.support.network.client.ClientRequest request)
            throws Exception {
        ClientLease lease = resolveHttpClient(request);
        HttpResponse<java.io.InputStream> response;
        try {
            response = lease.client().send(toHttpRequest(request), HttpResponse.BodyHandlers.ofInputStream());
        } catch (Exception | Error e) {
            lease.close();
            throw e;
        }
        java.io.InputStream raw = response.body();
        java.io.InputStream guarded = raw == null ? java.io.InputStream.nullInputStream()
                : new java.io.FilterInputStream(raw) {
                    private boolean closed;

                    @Override
                    public void close() throws java.io.IOException {
                        if (closed) {
                            return;
                        }
                        closed = true;
                        try {
                            super.close();
                        } finally {
                            lease.close();
                        }
                    }
                };
        return toClientResponse(request, response, null, guarded, lease);
    }

    /**
     * 将 {@link ClientRequest} 转换为 JDK {@link HttpRequest}（整段与流式共用）。
     *
     * @param request 封装好的请求对象
     * @return JDK 请求对象
     */
    private HttpRequest toHttpRequest(com.chua.common.support.network.client.ClientRequest request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(request.getUrl()))
                .timeout(Duration.ofMillis(request.getReadTimeout()));
        if (request.getHeaders() != null) {
            for (Map.Entry<String, String> entry : request.getHeaders().toMap().entrySet()) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
        switch (request.getMethod()) {
            case GET:
                builder.GET();
                break;
            case DELETE:
                builder.method("DELETE", bodyPublisher(request));
                break;
            case POST:
                builder.POST(bodyPublisher(request));
                break;
            case PUT:
                builder.PUT(bodyPublisher(request));
                break;
            case PATCH:
                builder.method("PATCH", bodyPublisher(request));
                break;
            case HEAD:
                builder.method("HEAD", HttpRequest.BodyPublishers.noBody());
                break;
            case OPTIONS:
                builder.method("OPTIONS", HttpRequest.BodyPublishers.noBody());
                break;
            default:
                // WebDAV 扩展方法（PROPFIND/PROPPATCH/MKCOL/COPY/MOVE/LOCK/UNLOCK 等）按方法名透传
                builder.method(request.getMethod().name(), bodyPublisher(request));
                break;
        }
        return builder.build();
    }

    /**
     * 将 JDK 响应封装为整段 {@link ClientResponse}。
     *
     * @param request  原始请求（重定向处理器判定用）
     * @param response JDK 响应
     * @param body     已物化的响应体字节
     * @return 整段响应对象
     */
    private ClientResponse toClientResponse(com.chua.common.support.network.client.ClientRequest request,
                                            HttpResponse<?> response, byte[] body) {
        return toClientResponse(request, response, body, null, null);
    }

    /**
     * 将 JDK 响应封装为 {@link ClientResponse}（整段或流式共用）。
     *
     * @param request  原始请求（重定向处理器判定用）
     * @param response JDK 响应
     * @param body     整段响应体字节（流式时为 {@code null}）
     * @param stream   流式响应体（整段时为 {@code null}）
     * @param lease    流式响应体所有者（整段时为 {@code null}）
     * @return 响应对象
     */
    private ClientResponse toClientResponse(com.chua.common.support.network.client.ClientRequest request,
                                            HttpResponse<?> response, byte[] body,
                                            java.io.InputStream stream, AutoCloseable lease) {
        ClientResponse cr = new ClientResponse();
        cr.setStatusCode(response.statusCode());
        if (stream != null) {
            cr.setBodyStream(stream, lease);
        } else {
            cr.setBody(body);
        }
        HttpHeader header = HttpHeader.create();
        response.headers().map().forEach((k, v) -> header.add(k, String.join(", ", v)));
        cr.setHeaders(header);
        if (!request.isFollowRedirects()) {
            Consumer<ClientResponse> handler = request.getRedirectHandler();
            if (handler != null && isRedirect(response.statusCode())) {
                handler.accept(cr);
            }
        }
        return cr;
    }

    /**
     * 根据请求体内容创建对应的 {@link HttpRequest.BodyPublisher}。
     *
     * <p>支持以下类型的请求体：</p>
     * <ul>
     *   <li>{@code null} — 返回 {@code noBody()}（空体）</li>
     *   <li>{@code byte[]} — 使用 {@code ofByteArray()}，适用二进制数据及{@link MultipartBody}序列化结果</li>
     *   <li>{@link String} — 使用 {@code ofString()}，适用 JSON/XML 等文本数据</li>
     *   <li>其他对象 — 调用 {@link Object#toString()} 转为字符串后发布</li>
     * </ul>
     *
     * @param request 请求对象
     * @return 对应的 BodyPublisher
     */
    private HttpRequest.BodyPublisher bodyPublisher(com.chua.common.support.network.client.ClientRequest request) {
        Object body = request.getBody();
        if (body == null) {
            return HttpRequest.BodyPublishers.noBody();
        }
        if (body instanceof byte[] b) {
            return HttpRequest.BodyPublishers.ofByteArray(b);
        }
        if (body instanceof String s) {
            return HttpRequest.BodyPublishers.ofString(s);
        }
        return HttpRequest.BodyPublishers.ofString(body.toString());
    }

    /**
     * 判断是否为重定向状态码（3xx）。
     *
     * @param statusCode HTTP 状态码
     * @return true 表示是重定向状态码
     */
    private static boolean isRedirect(int statusCode) {
        return statusCode >= 300 && statusCode < 400;
    }

    /**
     * 异步执行 HTTP 请求。
     *
     * <p>使用 JDK HttpClient 的 {@link HttpClient#sendAsync(HttpRequest, HttpResponse.BodyHandler)}
     * 方法实现真正的异步 I/O，无需额外线程。与默认的虚拟线程包装实现不同，
     * 此方法不会阻塞任何线程，完全由 JDK 内部的 NIO 事件驱动。</p>
     *
     * <p><b>优势：</b></p>
     * <ul>
     *   <li>零阻塞 — 请求发送和响应读取完全异步</li>
     *   <li>资源高效 — 使用少量 I/O 线程处理大量并发请求</li>
     *   <li>与虚拟线程互补 — 虚拟线程处理 CPU 密集型回调，NIO 处理网络 I/O</li>
     * </ul>
     *
     * @param request 封装好的请求对象
     * @return 异步任务，完成时包含 {@link ClientResponse} 响应对象
     */
    @Override
    public Mono<ClientResponse> executeAsync(ClientRequest request) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(request.getUrl()))
                    .timeout(Duration.ofMillis(request.getReadTimeout()));

            if (request.getHeaders() != null) {
                for (Map.Entry<String, String> entry : request.getHeaders().toMap().entrySet()) {
                    builder.header(entry.getKey(), entry.getValue());
                }
            }

            switch (request.getMethod()) {
                case GET:
                    builder.GET();
                    break;
                case DELETE:
                    builder.method("DELETE", bodyPublisher(request));
                    break;
                case POST:
                    builder.POST(bodyPublisher(request));
                    break;
                case PUT:
                    builder.PUT(bodyPublisher(request));
                    break;
                case PATCH:
                    builder.method("PATCH", bodyPublisher(request));
                    break;
                case HEAD:
                    builder.method("HEAD", HttpRequest.BodyPublishers.noBody());
                    break;
                case OPTIONS:
                    builder.method("OPTIONS", HttpRequest.BodyPublishers.noBody());
                    break;
                default:
                    // WebDAV 扩展方法（PROPFIND/PROPPATCH/MKCOL/COPY/MOVE/LOCK/UNLOCK 等）按方法名透传
                    builder.method(request.getMethod().name(), bodyPublisher(request));
                    break;
            }

            ClientLease lease = resolveHttpClient(request);
            CompletableFuture<HttpResponse<byte[]>> future;
            try {
                future = lease.client().sendAsync(builder.build(), BYTE_ARRAY_HANDLER);
            } catch (RuntimeException | Error e) {
                lease.close();
                throw e;
            }
            // 保持原 future，确保 Reactor 取消仍能传递到底层请求。
            future.whenComplete((response, failure) -> lease.close());
            return Mono.fromFuture(future).map(response -> {
                ClientResponse cr = new ClientResponse();
                cr.setStatusCode(response.statusCode());
                cr.setBody(response.body());
                HttpHeader header = HttpHeader.create();
                response.headers().map().forEach((k, v) -> header.add(k, String.join(", ", v)));
                cr.setHeaders(header);
                if (!request.isFollowRedirects()) {
                    Consumer<ClientResponse> handler = request.getRedirectHandler();
                    if (handler != null && isRedirect(response.statusCode())) {
                        handler.accept(cr);
                    }
                }
                return cr;
            }).onErrorMap(e -> new RuntimeException("HTTP async request failed: " + request.getUrl(), e));
        } catch (Exception e) {
            return Mono.error(new RuntimeException("HTTP async request failed: " + request.getUrl(), e));
        }
    }

    /**
     * 获取执行器名称。
     *
     * @return 固定返回 {@code "jdk"}
     */
    @Override
    public String getName() {
        return "jdk";
    }

    /**
     * 判断当前环境是否支持此执行器。
     *
     * <p>JDK 内置执行器始终可用，无需外部依赖。</p>
     *
     * @return 始终返回 true
     */
    @Override
    public boolean isAvailable() {
        return true;
    }

    /**
     * 发起有序关闭并释放执行器持有的客户端；已提交请求继续完成。
     */
    @Override
    public void close() {
        synchronized (customClients) {
            if (closed) {
                return;
            }
            closed = true;
            redirectClient.shutdown();
            noRedirectClient.shutdown();
            customClients.values().forEach(lease -> lease.client().shutdown());
            customClients.clear();
        }
    }
}
