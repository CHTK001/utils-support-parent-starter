package com.chua.tdengine.support.client;

/**
 * TDengine REST 调用异常，携带 HTTP 状态码与 TDengine 错误码。
 *
 * <p>TDengine taosAdapter 的错误体形如 {@code {"code":8,"desc":"..."}}（3.x）或
 * {@code {"status":"error","code":8,"desc":"..."}}（2.x）；鉴权失败可能是 401/403。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class TdengineException extends IllegalStateException {

    /**
     * 序列化标识
     */
    private static final long serialVersionUID = 1L;

    /**
     * 传输层失败的固定错误码
     */
    public static final int TRANSPORT_ERROR = -1;

    /**
     * HTTP 状态码；传输层失败为 0
     */
    private final int statusCode;

    /**
     * TDengine 错误码；未知为 -1
     */
    private final int code;

    /**
     * 构造异常。
     *
     * @param statusCode HTTP 状态码，传输层失败用 0
     * @param code       TDengine 错误码，未知用 -1
     * @param message    可读说明
     */
    public TdengineException(int statusCode, int code, String message) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
    }

    /**
     * 构造带原因的异常。
     *
     * @param statusCode HTTP 状态码
     * @param code       TDengine 错误码
     * @param message    可读说明
     * @param cause      原因
     */
    public TdengineException(int statusCode, int code, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.code = code;
    }

    /**
     * 构造传输层失败异常。
     *
     * @param message 可读说明
     * @param cause   原因
     * @return 异常
     */
    public static TdengineException transport(String message, Throwable cause) {
        return new TdengineException(0, TRANSPORT_ERROR, message, cause);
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
     * TDengine 错误码。
     *
     * @return 错误码；未知为 -1
     */
    public int code() {
        return code;
    }
}
