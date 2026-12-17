package com.chua.captcha.verify.support;

import com.chua.captcha.verify.CaptchaVerifyConfig;
import com.chua.captcha.verify.CaptchaVerifyResult;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.utils.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 第三方验证码校验的公共 HTTP/JSON 支撑。
 *
 * <p>各服务商实现只描述参数与签名，请求发送与结果解析统一在这里，
 * 保证超时、代理与错误结果码口径一致。</p>
 *
 * @author CH
 * @since 4.0.0
 */
final class VerifyHttp {

    /** form 提交的 Content-Type */
    static final String FORM = "application/x-www-form-urlencoded";

    /** JSON 提交的 Content-Type */
    static final String JSON = "application/json; charset=utf-8";

    private VerifyHttp() {
    }

    /**
     * HTTP 响应快照。
     *
     * @param status 状态码
     * @param body   响应体
     */
    record Response(int status, String body) {

        /**
         * 是否 2xx。
         *
         * @return 2xx 返回 true
         */
        boolean success() {
            return status >= 200 && status < 300;
        }
    }

    /**
     * 发送 POST 请求。
     *
     * @param url         目标地址
     * @param contentType 内容类型
     * @param body        请求体
     * @param headers     额外请求头（可为 null）
     * @param config      超时与代理配置
     * @return 响应快照
     */
    static Response post(String url, String contentType, String body, Map<String, String> headers,
                         CaptchaVerifyConfig config) {
        ClientRequest request = ClientRequest.of(url, HttpMethod.POST);
        request.header("Content-Type", contentType);
        request.header("Accept", "application/json");
        if (headers != null) {
            headers.forEach(request::header);
        }
        request.setBody(body);
        request.setConnectTimeout(config.connectTimeout());
        request.setReadTimeout(config.readTimeout());
        String proxyHost = config.proxyHost();
        int proxyPort = config.proxyPort();
        if (StringUtils.isNotBlank(proxyHost) && proxyPort > 0) {
            request.setProxy(proxyHost, proxyPort);
        }
        ClientResponse response = HttpClientFactory.getClient().execute(request);
        return new Response(response.getStatusCode(), response.getBodyString());
    }

    /**
     * 表单编码：值做 URL 编码，键保持原样（服务商要求固定键名）。
     *
     * @param form 表单参数
     * @return 编码后的请求体
     */
    static String formBody(Map<String, String> form) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(entry.getKey())
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8));
        }
        return builder.toString();
    }

    /**
     * 有序表单容器（部分服务商要求参数顺序与签名一致）。
     *
     * @param key   键
     * @param value 值
     * @return 单参数表单
     */
    static Map<String, String> form(String key, String value) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put(key, value);
        return form;
    }

    /**
     * 解析 JSON 响应体，空体或非法 JSON 返回 null。
     *
     * @param body 响应体
     * @return JSON 节点
     */
    static JsonNode parse(String body) {
        if (StringUtils.isBlank(body)) {
            return null;
        }
        try {
            return Json.parse(body);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 逐级取子节点，缺失返回 null。
     *
     * @param node 根节点
     * @param path 键路径
     * @return 子节点
     */
    static JsonNode at(JsonNode node, String... path) {
        JsonNode current = node;
        for (String key : path) {
            if (current == null) {
                return null;
            }
            current = current.get(key);
        }
        return current;
    }

    /**
     * 读字符串值，缺失或空返回空串。
     *
     * @param node 节点
     * @param key  键
     * @return 字符串值
     */
    static String text(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        if (value == null || value.isMissingValue()) {
            return "";
        }
        String text = value.toStringValue();
        return text == null ? "" : text;
    }

    /**
     * 读布尔值，缺失返回 false。
     *
     * @param node 节点
     * @param key  键
     * @return 布尔值
     */
    static boolean bool(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        if (value == null || value.isMissingValue()) {
            return false;
        }
        return value.toBooleanValue(false);
    }

    /**
     * HTTP 状态码非 2xx 时的统一失败结果。
     *
     * @param provider 服务商别名
     * @param response 响应快照
     * @return 失败结果
     */
    static CaptchaVerifyResult httpFailure(String provider, Response response) {
        return CaptchaVerifyResult.fail(provider, "HTTP_" + response.status(),
                "验证码服务响应异常（HTTP " + response.status() + "）");
    }
}
