package com.chua.cloudflare.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.http.HttpMethod;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/**
 * Cloudflare API 调用请求（通用调用载体）。
 *
 * <p>把「方法 + 路径 + 查询参数 + 请求体」收敛为一个不可变对象，避免通用入口出现
 * 四个以上的位置参数；资源域门面与调用方都通过本记录构造请求。</p>
 *
 * <pre>{@code
 * // 无参数 GET
 * client.call(CloudflareRequest.of(HttpMethod.GET, "/zones"));
 * // 带查询参数的 GET
 * client.call(CloudflareRequest.of(HttpMethod.GET, "/zones", Map.of("name", "example.com"), null));
 * // POST
 * client.call(CloudflareRequest.of(HttpMethod.POST, "/zones", payload));
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @param method  HTTP 方法，为 null 时默认 GET
 * @param path    API 路径（不含 baseurl），必填
 * @param params  查询参数（不可变），为 null 时视为空
 * @param payload 请求体，为 null 时表示无请求体
 */
public record CloudflareRequest(HttpMethod method, String path,
                                Map<String, String> params, Object payload) {

    /**
     * 规范构造器：方法与路径做缺省与校验，查询参数做防御性拷贝。
     *
     * @param method  HTTP 方法
     * @param path    API 路径
     * @param params  查询参数
     * @param payload 请求体
     */
    public CloudflareRequest {
        method = method == null ? HttpMethod.GET : method;
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        params = params == null
                ? Map.of()
                : Collections.unmodifiableMap(Wraps.linkedMap(params));
    }

    /**
     * 构造无参数请求。
     *
     * @param method HTTP 方法
     * @param path   API 路径
     * @return 请求
     */
    public static CloudflareRequest of(HttpMethod method, String path) {
        return new CloudflareRequest(method, path, null, null);
    }

    /**
     * 构造带请求体的请求（无查询参数）。
     *
     * @param method  HTTP 方法
     * @param path    API 路径
     * @param payload 请求体
     * @return 请求
     */
    public static CloudflareRequest of(HttpMethod method, String path, Object payload) {
        return new CloudflareRequest(method, path, null, payload);
    }

    /**
     * 构造完整请求。
     *
     * @param method  HTTP 方法
     * @param path    API 路径
     * @param params  查询参数（可空）
     * @param payload 请求体（可空）
     * @return 请求
     */
    public static CloudflareRequest of(HttpMethod method, String path,
                                       Map<String, String> params, Object payload) {
        return new CloudflareRequest(method, path, params, payload);
    }

    /**
     * 是否存在查询参数。
     *
     * @return true 表示有查询参数
     */
    public boolean hasParams() {
        return !params.isEmpty();
    }
}
