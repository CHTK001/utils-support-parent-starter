package com.chua.captcha.verify;

/**
 * 第三方验证码校验结果。
 *
 * @param success  是否通过
 * @param provider 服务商别名（aliyun/geetest/tencent/turnstile）
 * @param code     服务商结果码或本模块错误码（PASS/EMPTY_TOKEN/UNSUPPORTED/HTTP_xxx/EXCEPTION…）
 * @param message  可读结果说明（通过时为服务商原样说明，失败时可直接展示给用户）
 * @author CH
 * @since 4.0.0
 */
public record CaptchaVerifyResult(boolean success, String provider, String code, String message) {

    /**
     * 校验通过。
     *
     * @param provider 服务商别名
     * @param code     服务商结果码
     * @param message  结果说明
     * @return 通过结果
     */
    public static CaptchaVerifyResult ok(String provider, String code, String message) {
        return new CaptchaVerifyResult(true, provider, code == null ? "PASS" : code, message);
    }

    /**
     * 校验失败。
     *
     * @param provider 服务商别名
     * @param code     结果码（服务商码或本模块错误码）
     * @param message  可读说明
     * @return 失败结果
     */
    public static CaptchaVerifyResult fail(String provider, String code, String message) {
        return new CaptchaVerifyResult(false, provider, code == null ? "FAIL" : code, message);
    }
}
