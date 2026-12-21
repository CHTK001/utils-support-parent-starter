package com.chua.enhance.support.linuxdo;

/**
 * Linux.do 客户端异常。
 *
 * <p>携带 HTTP 状态码、响应体摘要与 Cloudflare 挑战标记，便于调用方区分
 * 「凭证/边缘挑战」与「接口错误」并给出可操作提示。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class LinuxDoException extends RuntimeException {

    /**
     * HTTP 状态码；网络层错误时为 0
     */
    private final int statusCode;

    /**
     * 原始响应体（可能被截断存储）；无响应时为 null
     */
    private final String responseBody;

    /**
     * 是否命中 Cloudflare 挑战
     */
    private final boolean cloudflareChallenge;

    /**
     * 构造客户端异常（网络/解析等无 HTTP 状态码场景）。
     *
     * @param message 错误信息
     */
    public LinuxDoException(String message) {
        this(message, null, 0, null, false);
    }

    /**
     * 构造客户端异常（网络/解析等无 HTTP 状态码场景）。
     *
     * @param message 错误信息
     * @param cause   根因
     */
    public LinuxDoException(String message, Throwable cause) {
        this(message, cause, 0, null, false);
    }

    /**
     * 构造带 HTTP 上下文的客户端异常。
     *
     * @param message             错误信息
     * @param statusCode          HTTP 状态码
     * @param responseBody        响应体摘要
     * @param cloudflareChallenge 是否命中 Cloudflare 挑战
     */
    public LinuxDoException(String message, int statusCode, String responseBody, boolean cloudflareChallenge) {
        this(message, null, statusCode, responseBody, cloudflareChallenge);
    }

    /**
     * 完整构造器。
     *
     * @param message             错误信息
     * @param cause               根因
     * @param statusCode          HTTP 状态码
     * @param responseBody        响应体摘要
     * @param cloudflareChallenge 是否命中 Cloudflare 挑战
     */
    public LinuxDoException(String message, Throwable cause, int statusCode,
                            String responseBody, boolean cloudflareChallenge) {
        super(message, cause);
        this.statusCode = statusCode;
        this.responseBody = responseBody;
        this.cloudflareChallenge = cloudflareChallenge;
    }

    /**
     * 获取 HTTP 状态码。
     *
     * @return 状态码；网络错误或解析错误返回 0
     */
    public int getStatusCode() {
        return statusCode;
    }

    /**
     * 获取响应体摘要。
     *
     * @return 响应体摘要；无响应返回 null
     */
    public String getResponseBody() {
        return responseBody;
    }

    /**
     * 是否由 Cloudflare 挑战导致。
     *
     * @return 命中挑战返回 true
     */
    public boolean isCloudflareChallenge() {
        return cloudflareChallenge;
    }
}
