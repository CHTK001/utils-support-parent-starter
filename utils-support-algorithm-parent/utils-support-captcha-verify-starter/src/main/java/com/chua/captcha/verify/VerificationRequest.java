package com.chua.captcha.verify;

/**
 * 登录验证请求（图形验证码 / 动态口令 / 第三方人机验证共用）。
 *
 * @param token    第三方人机验证的一次性凭证（图形验证码与动态口令不用，置空）
 * @param code     用户输入（图形验证码文本 / TOTP 6 位码）
 * @param key      图形验证码标识（服务端签发，用它取答案）
 * @param secret   动态口令密钥（Base32；由业务从用户资料取，调用方负责保管，不落日志）
 * @param clientIp 用户出口 IP（第三方校验可能用到）
 * @author CH
 * @since 4.0.0
 */
public record VerificationRequest(String token, String code, String key, String secret, String clientIp) {

    public VerificationRequest {
        token = trim(token);
        code = trim(code);
        key = trim(key);
        secret = trim(secret);
        clientIp = trim(clientIp);
    }

    /**
     * 图形验证码请求。
     *
     * @param key  服务端签发的验证码标识
     * @param code 用户输入的验证码
     * @return 验证请求
     */
    public static VerificationRequest graphical(String key, String code) {
        return new VerificationRequest(null, code, key, null, null);
    }

    /**
     * 动态口令（TOTP）请求。
     *
     * @param secret Base32 密钥
     * @param code   用户输入的 6 位码
     * @return 验证请求
     */
    public static VerificationRequest totp(String secret, String code) {
        return new VerificationRequest(null, code, null, secret, null);
    }

    /**
     * 第三方人机验证请求。
     *
     * @param token    一次性凭证
     * @param clientIp 用户出口 IP（可空）
     * @return 验证请求
     */
    public static VerificationRequest thirdParty(String token, String clientIp) {
        return new VerificationRequest(token, null, null, null, clientIp);
    }

    /**
     * 是否带用户输入。
     *
     * @return 有输入返回 true
     */
    public boolean hasCode() {
        return !code.isEmpty();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
