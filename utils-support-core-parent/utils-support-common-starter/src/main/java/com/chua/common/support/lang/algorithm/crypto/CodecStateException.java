// A20/A30/A31: 错误提示文案含协议关键字面量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

/**
 * Codec 状态类异常：初始化/角色/提供者状态不满足时抛出，携带 {@link CodecErrorCode}。
 *
 * <p>继承 {@link IllegalStateException} 是兼容口径——既有按状态错误 catch 的代码
 * （如「客户端不能解密」）无需改动。参数类错误走 {@link CodecException}，
 * 状态类错误走本异常，两者错误码类型统一。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class CodecStateException extends IllegalStateException {

    /**
     * 错误码
     */
    private final CodecErrorCode errorCode;

    /**
     * 构造异常。
     *
     * @param errorCode 错误码
     * @param message   可读文案
     */
    public CodecStateException(CodecErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    /**
     * 构造异常（保留原因链）。
     *
     * @param errorCode 错误码
     * @param message   可读文案
     * @param cause     原始异常
     */
    public CodecStateException(CodecErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    /**
     * 稳定错误码，供宿主映射业务文案。
     *
     * @return 错误码
     */
    public CodecErrorCode errorCode() {
        return errorCode;
    }

    /**
     * 稳定错误码字符串。
     *
     * @return 错误码字符串
     */
    public String code() {
        return errorCode == null ? null : errorCode.code();
    }
}
