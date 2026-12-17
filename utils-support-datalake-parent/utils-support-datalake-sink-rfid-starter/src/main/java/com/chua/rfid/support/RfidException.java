package com.chua.rfid.support;

/**
 * RFID 异常。
 *
 * <p>两种语义共用同一异常类型：</p>
 * <ul>
 *   <li>本地异常（连接失败、报文畸形、超时）：{@link #getErrorCode()} 为 {@code 0}；</li>
 *   <li>对端返回的错误码响应：{@link #getErrorCode()} 为厂商错误码原值（见本类常量）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class RfidException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * 未携带错误码（本地异常）。
     */
    public static final int NO_ERROR_CODE = 0;

    /**
     * 错误码：命令参数非法。
     */
    public static final int INVALID_PARAMETER = 0x01;

    /**
     * 错误码：无标签回应（盘存区内无标签）。
     */
    public static final int NO_TAG = 0x02;

    /**
     * 错误码：CRC 校验失败。
     */
    public static final int CRC_ERROR = 0x03;

    /**
     * 错误码：读写器忙。
     */
    public static final int DEVICE_BUSY = 0x04;

    /**
     * 错误码：标签已锁定，拒绝写入。
     */
    public static final int TAG_LOCKED = 0x05;

    /**
     * 错误码：参数越界（地址/长度超出标签存储区）。
     */
    public static final int OUT_OF_RANGE = 0x06;

    /**
     * 错误码：认证/口令校验失败。
     */
    public static final int ACCESS_DENIED = 0x07;

    /**
     * 对端错误码，{@link #NO_ERROR_CODE} 表示本地异常。
     */
    private final int errorCode;

    /**
     * 创建本地异常。
     *
     * @param message 异常描述
     */
    public RfidException(String message) {
        this(NO_ERROR_CODE, message, null);
    }

    /**
     * 创建本地异常。
     *
     * @param message 异常描述
     * @param cause   根因
     */
    public RfidException(String message, Throwable cause) {
        this(NO_ERROR_CODE, message, cause);
    }

    /**
     * 创建携带错误码的异常。
     *
     * @param errorCode 对端错误码
     * @param message   异常描述
     */
    public RfidException(int errorCode, String message) {
        this(errorCode, message, null);
    }

    /**
     * 创建携带错误码的异常。
     *
     * @param errorCode 对端错误码
     * @param message   异常描述
     * @param cause     根因
     */
    public RfidException(int errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    /**
     * 获取对端错误码。
     *
     * @return 错误码，{@link #NO_ERROR_CODE} 表示本地异常
     */
    public int getErrorCode() {
        return errorCode;
    }

    /**
     * 是否为对端返回的错误响应。
     *
     * @return 携带非零错误码时返回 {@code true}
     */
    public boolean isProtocolException() {
        return errorCode != NO_ERROR_CODE;
    }

    /**
     * 把错误响应转换为异常实例。
     *
     * @param command   原始命令名
     * @param errorCode 对端错误码
     * @return 异常实例
     */
    public static RfidException ofCommand(String command, int errorCode) {
        return new RfidException(errorCode,
                "RFID 错误响应: 命令=" + command
                        + ", 错误码=0x" + Integer.toHexString(errorCode & 0xFF)
                        + " (" + describe(errorCode) + ")");
    }

    /**
     * 把错误码翻译为中文说明。
     *
     * @param errorCode 错误码
     * @return 说明文本
     */
    public static String describe(int errorCode) {
        return switch (errorCode) {
            case INVALID_PARAMETER -> "参数非法";
            case NO_TAG -> "无标签回应";
            case CRC_ERROR -> "CRC 校验失败";
            case DEVICE_BUSY -> "读写器忙";
            case TAG_LOCKED -> "标签已锁定";
            case OUT_OF_RANGE -> "参数越界";
            case ACCESS_DENIED -> "口令校验失败";
            default -> "未知错误码";
        };
    }
}
