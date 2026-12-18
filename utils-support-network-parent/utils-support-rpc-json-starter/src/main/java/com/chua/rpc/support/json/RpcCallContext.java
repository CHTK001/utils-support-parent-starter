package com.chua.rpc.support.json;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 当前 JSON-RPC 调用的传输上下文。
 *
 * <p>JSON-RPC 服务端直接调用业务 Bean，没有 Servlet 请求对象；业务侧要读请求头
 * （令牌、版本、来源）或来源地址，必须由传输层在调用期间挂到线程上下文上。</p>
 *
 * <p>生命周期：{@code JsonRpcServer#handleHttp} 在治理校验通过、调用业务实现之前
 * {@link #bind}，调用结束（含异常）后 {@link #clear}。线程池复用下不清会串号。</p>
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
     * 请求头（键统一小写）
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
     * 绑定调用上下文。
     *
     * @param serviceName   服务名
     * @param headers       请求头（可为 null）
     * @param remoteAddress 调用方地址
     */
    static void bind(String serviceName, Map<String, String> headers, String remoteAddress) {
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
     * 清理调用上下文。
     */
    static void clear() {
        CURRENT.remove();
    }

    /**
     * 取当前调用上下文。
     *
     * @return 上下文；不在 JSON-RPC 调用线程内时为 null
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
}
