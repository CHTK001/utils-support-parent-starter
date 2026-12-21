package com.chua.common.support.network.nlip;

/**
 * NLIP 调用异常。
 *
 * <p>非 2xx 响应、响应体无法解析为 NLIP 报文、或报文缺少必需字段时抛出。
 * 异常信息里带上状态码与服务端返回的正文片段，便于定位对端拒绝原因
 * （参考实现在同等场景下抛 {@code HTTPException(400, detail)}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class NlipException extends RuntimeException {

    /**
     * HTTP 状态码；非 HTTP 层失败（如解析失败）为 0。
     */
    private final int statusCode;

    /**
     * 服务端返回的原始响应正文，可为 null。
     */
    private final String responseBody;

    /**
     * 构造异常。
     *
     * @param message 异常信息
     */
    public NlipException(String message) {
        this(message, 0, null, null);
    }

    /**
     * 构造异常。
     *
     * @param message 异常信息
     * @param cause   原因
     */
    public NlipException(String message, Throwable cause) {
        this(message, 0, null, cause);
    }

    /**
     * 构造异常。
     *
     * @param message      异常信息
     * @param statusCode   HTTP 状态码，0 表示非 HTTP 层失败
     * @param responseBody 服务端响应正文
     */
    public NlipException(String message, int statusCode, String responseBody) {
        this(message, statusCode, responseBody, null);
    }

    /**
     * 构造异常。
     *
     * @param message      异常信息
     * @param statusCode   HTTP 状态码，0 表示非 HTTP 层失败
     * @param responseBody 服务端响应正文
     * @param cause        原因
     */
    public NlipException(String message, int statusCode, String responseBody, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.responseBody = responseBody;
    }

    /**
     * HTTP 状态码。
     *
     * @return 状态码，0 表示非 HTTP 层失败
     */
    public int getStatusCode() {
        return statusCode;
    }

    /**
     * 服务端返回的原始响应正文。
     *
     * @return 正文，可能为 null
     */
    public String getResponseBody() {
        return responseBody;
    }
}
