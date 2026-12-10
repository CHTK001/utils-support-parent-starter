package com.chua.cloudflare.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;
import lombok.Getter;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare API v4 调用失败异常。
 *
 * <p>承载 HTTP 状态码、Cloudflare 错误数组（{@code errors}）与告警消息数组（{@code messages}），
 * 便于调用方按错误码（如 {@code 7003}、{@code 9003}）区分「认证失败 / 权限不足 / 资源不存在 /
 * 上游错误」等场景，而不是只拿到一句通用消息。</p>
 *
 * <p>典型用法：</p>
 * <pre>{@code
 * try {
 *     client.get("/zones");
 * } catch (CloudflareApiException e) {
 *     log.error("Cloudflare 调用失败 status={} errors={}", e.getStatus(), e.getErrors());
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Getter
public class CloudflareApiException extends RuntimeException {

    private static final long serialVersionUID = 1L; // 串行版本uid

    /**
     * HTTP 状态码；网络层异常（超时、连接失败）时为 {@code 0}。
     */
    private final int status;

    /**
     * Cloudflare 响应体 {@code errors} 数组。
     */
    private final List<Map<String, Object>> errors;

    /**
     * Cloudflare 响应体 {@code messages} 数组（告警，不阻断成功）。
     */
    private final List<Map<String, Object>> messages;

    /**
     * 构造异常。
     *
     * @param status   HTTP 状态码
     * @param errors   {@code errors} 数组，可为 null
     * @param messages {@code messages} 数组，可为 null
     */
    public CloudflareApiException(int status, List<Map<String, Object>> errors,
                                 List<Map<String, Object>> messages) {
        super(buildMessage(status, errors, messages));
        this.status = status;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
        this.messages = messages == null ? List.of() : List.copyOf(messages);
    }

    /**
     * 构造异常（附带原始响应体文本，便于排障）。
     *
     * @param status   HTTP 状态码
     * @param body     原始响应体
     * @param errors   {@code errors} 数组，可为 null
     * @param messages {@code messages} 数组，可为 null
     */
    public CloudflareApiException(int status, String body,
                                 List<Map<String, Object>> errors,
                                 List<Map<String, Object>> messages) {
        super(buildMessage(status, errors, messages, body));
        this.status = status;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
        this.messages = messages == null ? List.of() : List.copyOf(messages);
    }

    /**
     * 构造网络层异常（超时、连接失败等，无 HTTP 状态码与响应体）。
     *
     * @param cause 底层异常
     */
    public CloudflareApiException(Throwable cause) {
        super("Cloudflare API 请求失败: " + (cause == null ? "未知原因" : cause.getMessage()), cause);
        this.status = 0;
        this.errors = List.of();
        this.messages = List.of();
    }

    /**
     * 拼接异常消息：优先取第一条错误码与消息，其次拼接全部错误，最后回落响应体。
     *
     * @param status   HTTP 状态码
     * @param errors   {@code errors} 数组
     * @param messages {@code messages} 数组
     * @return 异常消息
     */
    private static String buildMessage(int status, List<Map<String, Object>> errors,
                                       List<Map<String, Object>> messages) {
        return buildMessage(status, errors, messages, null);
    }

    /**
     * 拼接异常消息（含原始响应体）。
     *
     * @param status   HTTP 状态码
     * @param errors   {@code errors} 数组
     * @param messages {@code messages} 数组
     * @param body     原始响应体
     * @return 异常消息
     */
    private static String buildMessage(int status, List<Map<String, Object>> errors,
                                       List<Map<String, Object>> messages, String body) {
        var msg = new StringBuilder("Cloudflare API failed: status=").append(status);
        if (errors != null && !errors.isEmpty()) {
            var first = errors.getFirst();
            Object code = first.get("code");
            Object message = first.get("message");
            if (code != null && message != null) {
                msg.append(", code=").append(code).append(", message=").append(message);
            } else if (message != null) {
                msg.append(", message=").append(message);
            } else if (code != null) {
                msg.append(", code=").append(code);
            }
        }
        if (StringUtils.isNotEmpty(body)) {
            msg.append(", body=").append(body);
        }
        return msg.toString();
    }

    /**
     * 获取第一条错误码（无错误时返回 {@code null}）。
     *
     * @return 错误码
     */
    public Integer getFirstErrorCode() {
        if (errors.isEmpty()) {
            return null;
        }
        Object code = errors.getFirst().get("code");
        return code instanceof Number n ? n.intValue() : null;
    }

    /**
     * 将错误数组归一化为可读文本列表。
     *
     * @return 形如 {@code [code=7003, message=...]} 的文本列表
     */
    @SuppressWarnings("unchecked")
    public List<String> getErrorTexts() {
        var out = Wraps.<String>list(errors.size());
        for (var error : errors) {
            out.add("code=" + error.get("code") + ", message=" + error.get("message"));
        }
        return out;
    }

    /**
     * 将告警数组归一化为可读文本列表。
     *
     * @return 告警文本列表
     */
    @SuppressWarnings("unchecked")
    public List<String> getMessageTexts() {
        var out = Wraps.<String>list(messages.size());
        for (var message : messages) {
            out.add("code=" + message.get("code") + ", message=" + message.get("message"));
        }
        return out;
    }
}
