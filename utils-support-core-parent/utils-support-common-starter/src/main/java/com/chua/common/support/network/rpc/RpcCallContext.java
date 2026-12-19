package com.chua.common.support.network.rpc;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 当前 RPC 调用的传输上下文（协议无关）。
 *
 * <p>RPC 服务端直接调用业务 Bean，没有 Servlet 请求对象；业务侧要读请求头（令牌、版本、
 * 来源）或来源地址，必须由<b>各协议实现</b>在调用期间挂到线程上下文上。</p>
 *
 * <p>谁负责 bind/clear：</p>
 * <ul>
 *   <li>JSON-RPC（{@code utils-support-rpc-json-starter}）：{@code JsonRpcServer#handleHttp} 读 HTTP 头后绑定；</li>
 *   <li>Dubbo（{@code utils-support-rpc-dubbo-starter}）：provider 侧过滤器从
 *       {@code RpcContext.getServerAttachment()} 取附件后绑定；consumer 侧过滤器把当前上下文写进附件；</li>
 *   <li>其它协议（sofa / zmq）：未桥接，取不到时为 {@code null}，调用方必须按「无凭据」处理。</li>
 * </ul>
 *
 * <p>线程池复用下不 clear 会串号：绑定方必须在 finally 里 {@link #clear()}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class RpcCallContext {

    /**
     * 当前线程的调用上下文
     */
    private static final ThreadLocal<RpcCallContext> CURRENT = new ThreadLocal<>();

    /**
     * 服务名（接口全限定名）
     */
    private final String serviceName;

    /**
     * 请求头/附件（键统一小写）
     */
    private final Map<String, String> headers;

    /**
     * 调用方地址
     */
    private final String remoteAddress;

    /**
     * 创建调用上下文。
     *
     * @param serviceName   服务名
     * @param headers       请求头（键统一小写）
     * @param remoteAddress 调用方地址
     */
    private RpcCallContext(String serviceName, Map<String, String> headers, String remoteAddress) {
        this.serviceName = serviceName;
        this.headers = headers;
        this.remoteAddress = remoteAddress;
    }

    /**
     * 绑定调用上下文（供各协议实现调用）。
     *
     * @param serviceName   服务名
     * @param headers       请求头/附件（键大小写不敏感，可为 null）
     * @param remoteAddress 调用方地址
     */
    public static void bind(String serviceName, Map<String, String> headers, String remoteAddress) {
        Map<String, String> copy = new LinkedHashMap<>();
        if (headers != null) {
            headers.forEach((key, value) -> {
                if (key != null && value != null) {
                    copy.put(key.toLowerCase(), value);
                }
            });
        }
        CURRENT.set(new RpcCallContext(serviceName, Collections.unmodifiableMap(copy), remoteAddress));
    }

    /**
     * 清理调用上下文（供各协议实现在 finally 里调用）。
     */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * 取当前调用上下文。
     *
     * @return 上下文；不在 RPC 调用线程内时为 null
     */
    public static RpcCallContext current() {
        return CURRENT.get();
    }

    /**
     * 服务名。
     *
     * @return 服务名
     */
    public String serviceName() {
        return serviceName;
    }

    /**
     * 调用方地址。
     *
     * @return 地址（可能为 null）
     */
    public String remoteAddress() {
        return remoteAddress;
    }

    /**
     * 取请求头（大小写不敏感）。
     *
     * @param name 头名
     * @return 头值；不存在时为 null
     */
    public String header(String name) {
        return name == null ? null : headers.get(name.toLowerCase());
    }

    /**
     * 全部请求头（只读）。
     *
     * @return 头映射
     */
    public Map<String, String> headers() {
        return headers;
    }
}
