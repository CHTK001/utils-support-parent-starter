// A20/A30/A31: 错误码字面量属协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

/**
 * {@link Codec} / {@link StreamCodec} 门户错误码。
 *
 * <p>宿主只按 {@link #code()} 映射业务文案，不再解析异常消息文本；异常类型与消息保持
 * 既有口径（未知类型/坏指纹等仍是参数错误），错误码只是附加的稳定标识。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum CodecErrorCode {

    /**
     * 类型名未注册（配置文件写错算法名时第一道拦截，不静默退化）。
     */
    UNKNOWN_TYPE("CODEC_UNKNOWN_TYPE"),

    /**
     * 密钥缺失、为空或格式非法（角色段数不对、公钥无法解析等）。
     */
    INVALID_KEY("CODEC_INVALID_KEY"),

    /**
     * 算法实现依赖的可选提供者不在类路径（如 SM4 缺 {@code bc}）。
     */
    PROVIDER_MISSING("CODEC_PROVIDER_MISSING"),

    /**
     * keylog 客户端配置的公钥指纹与实际公钥不匹配（公钥可能被替换）。
     */
    PIN_MISMATCH("CODEC_PIN_MISMATCH"),

    /**
     * 生产门禁开启时，keylog 客户端公钥缺少 {@code #指纹} 钉死段。
     */
    PIN_REQUIRED("CODEC_PIN_REQUIRED"),

    /**
     * 当前角色不具备所请求的方向（客户端解密、服务端加密等）。
     */
    ROLE_NOT_ALLOWED("CODEC_ROLE_NOT_ALLOWED"),

    /**
     * 加密失败（密钥派生或密码运算异常）。
     */
    ENCRYPT_FAILED("CODEC_ENCRYPT_FAILED"),

    /**
     * 解密失败（认证标签不匹配、帧格式非法、密钥不匹配等）。
     */
    DECRYPT_FAILED("CODEC_DECRYPT_FAILED");

    /**
     * 稳定错误码字符串，供宿主映射与日志检索。
     */
    private final String code;

    CodecErrorCode(String code) {
        this.code = code;
    }

    /**
     * 稳定错误码字符串。
     *
     * @return 错误码，如 {@code CODEC_UNKNOWN_TYPE}
     */
    public String code() {
        return code;
    }
}
