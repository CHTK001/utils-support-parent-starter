package com.chua.captcha.verify;

/**
 * 第三方验证码校验请求。
 *
 * <p>token 是前端验证码组件回调给出的一次性凭证原始串：</p>
 * <ul>
 *   <li>turnstile：token 原文（CF 返回的一串字符）</li>
 *   <li>aliyun：{@code captchaVerifyParam} 原文（阿里云返回的 JSON 串）</li>
 *   <li>geetest：前端 {@code getValidate()} 结果的 JSON 串（含 lot_number/captcha_output/pass_token/gen_time）</li>
 *   <li>tencent：前端回调结果的 JSON 串（含 ticket/randstr）</li>
 * </ul>
 * 具体解析由各实现负责，门户与业务层只透传原始串。
 *
 * @param token    验证码一次性凭证
 * @param clientIp 用户出口 IP（部分服务商用于风控，可为空）
 * @author CH
 * @since 4.0.0
 */
public record CaptchaVerifyRequest(String token, String clientIp) {

    public CaptchaVerifyRequest {
        token = token == null ? "" : token.trim();
        clientIp = clientIp == null ? "" : clientIp.trim();
    }

    /**
     * 只用凭证构造请求（不带 IP）。
     *
     * @param token 一次性凭证
     * @return 校验请求
     */
    public static CaptchaVerifyRequest of(String token) {
        return new CaptchaVerifyRequest(token, null);
    }

    /**
     * 凭证是否为空：空凭证一律判为校验失败，不发请求到服务商。
     *
     * @return 空则返回 true
     */
    public boolean isEmpty() {
        return token.isEmpty();
    }
}
