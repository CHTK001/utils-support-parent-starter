package com.chua.sonnetdb.support.client;

/**
 * SonnetDB 调用异常，携带 HTTP 状态码与服务端错误标识。
 *
 * <p>服务端错误体为 {@code {"error":"<标识>","message":"<说明>"}}，常见标识：
 * {@code unauthorized} / {@code forbidden} / {@code db_not_found} / {@code sql_error} /
 * {@code bulk_ingest_error}。NDJSON 流中的错误行同样按此抛出。</p>
 *
 * <p>传输层失败（连接拒绝、超时、响应截断）以 {@link #transport(String, Throwable)} 构造，
 * 状态码为 0、标识为 {@code transport_error}，便于调用方区分「后端拒绝」与「链路不通」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class SonnetdbException extends IllegalStateException {

    /**
     * 序列化标识
     */
    private static final long serialVersionUID = 1L;

    /**
     * 传输层失败的固定错误标识
     */
    public static final String TRANSPORT_ERROR = "transport_error";

    /**
     * HTTP 状态码；传输层失败为 0
     */
    private final int statusCode;

    /**
     * 服务端错误标识
     */
    private final String errorCode;

    /**
     * 构造异常。
     *
     * @param statusCode HTTP 状态码，传输层失败用 0
     * @param errorCode  服务端错误标识
     * @param message    可读说明
     */
    public SonnetdbException(int statusCode, String errorCode, String message) {
        super(message);
        this.statusCode = statusCode;
        this.errorCode = errorCode;
    }

    /**
     * 构造带原因的异常。
     *
     * @param statusCode HTTP 状态码，传输层失败用 0
     * @param errorCode  服务端错误标识
     * @param message    可读说明
     * @param cause      原因
     */
    public SonnetdbException(int statusCode, String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.errorCode = errorCode;
    }

    /**
     * 构造传输层失败异常。
     *
     * @param message 可读说明
     * @param cause   原因
     * @return 异常实例
     */
    public static SonnetdbException transport(String message, Throwable cause) {
        return new SonnetdbException(0, TRANSPORT_ERROR, message, cause);
    }

    /**
     * HTTP 状态码。
     *
     * @return 状态码；传输层失败为 0
     */
    public int statusCode() {
        return statusCode;
    }

    /**
     * 服务端错误标识。
     *
     * @return 错误标识
     */
    public String errorCode() {
        return errorCode;
    }
}
