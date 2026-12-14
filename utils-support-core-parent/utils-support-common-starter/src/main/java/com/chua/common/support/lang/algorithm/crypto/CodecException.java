// A20/A30/A31: 错误提示文案含协议关键字面量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

/**
 * Codec 门户异常：携带稳定 {@link CodecErrorCode}。
 *
 * <p>继承 {@link IllegalArgumentException} 是兼容口径——既有调用方按参数错误
 * catch 的代码无需改动，新调用方按 {@link #errorCode()} 映射业务文案即可。
 * 运行时运算失败类错误（加密/解密失败） historically 抛
 * {@link IllegalStateException}，本异常同样保持参数错误语义，运算失败场景
 * 由各实现在门户层归一为本异常并保留 cause 链。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class CodecException extends IllegalArgumentException {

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
    public CodecException(CodecErrorCode errorCode, String message) {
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
    public CodecException(CodecErrorCode errorCode, String message, Throwable cause) {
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
