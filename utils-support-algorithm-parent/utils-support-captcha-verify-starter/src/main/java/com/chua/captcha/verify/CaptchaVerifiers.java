package com.chua.captcha.verify;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Locale;
import java.util.Set;

/**
 * 第三方验证码校验门户：按服务商别名取实现并执行校验。
 *
 * <p>别名口径：阿里云验证码 {@code aliyun}、极验 {@code geetest}、腾讯云验证码 {@code tencent}、
 * Cloudflare Turnstile {@code turnstile}。实现经本模块 {@code META-INF/extensions} 索引注册，
 * 门户只做解析与显式失败，不做静默回落（拿错服务商的密钥校验必然失败，静默回落会掩盖配置错误）。</p>
 *
 * <p>判断口径：需要「把前端验证码组件的结果交给服务商换服务端结论」时用本门户；
 * 需要「打码平台解出别人的验证码」用 {@code utils-support-captcha-starter} 的 {@code CaptchaParser}；
 * 需要「自己出题自己校验」用 {@code spring-support-common-starter} 的图形验证码。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public final class CaptchaVerifiers {

    private CaptchaVerifiers() {
    }

    /**
     * 已注册的全部服务商别名（框架统一大写）。
     *
     * @return 别名集合
     */
    public static Set<String> extensions() {
        return ServiceProvider.of(CaptchaVerifier.class).getExtensions();
    }

    /**
     * 按别名取实现，未注册抛明确异常。
     *
     * @param provider 服务商别名
     * @return 实现
     */
    public static CaptchaVerifier get(String provider) {
        String key = normalize(provider);
        CaptchaVerifier verifier = ServiceProvider.of(CaptchaVerifier.class).getExtension(key);
        if (verifier == null) {
            throw new IllegalStateException("第三方验证码服务未注册: " + provider + "，已注册: " + extensions());
        }
        return verifier;
    }

    /**
     * 是否已注册该服务商。
     *
     * @param provider 服务商别名
     * @return 支持返回 true
     */
    public static boolean supports(String provider) {
        try {
            get(provider);
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /**
     * 执行服务端校验。
     *
     * <p>空凭证直接判失败（不请求服务商）；服务商未注册、配置缺失、网络异常一律转成失败结果，
     * 保证调用方只需要看 {@link CaptchaVerifyResult#success()}，不必处理异常分支。</p>
     *
     * @param provider 服务商别名
     * @param request  校验请求
     * @param config   服务商配置
     * @return 校验结果
     */
    public static CaptchaVerifyResult verify(String provider, CaptchaVerifyRequest request, CaptchaVerifyConfig config) {
        String key = normalize(provider);
        if (request == null || request.isEmpty()) {
            return CaptchaVerifyResult.fail(key, "EMPTY_TOKEN", "请先完成人机验证");
        }
        CaptchaVerifier verifier;
        try {
            verifier = get(provider);
        } catch (IllegalStateException e) {
            return CaptchaVerifyResult.fail(key, "UNSUPPORTED", e.getMessage());
        }
        try {
            CaptchaVerifyResult result = verifier.verify(request, config == null ? CaptchaVerifyConfig.empty() : config);
            return result == null ? CaptchaVerifyResult.fail(key, "FAIL", "验证码服务未返回结果") : result;
        } catch (RuntimeException e) {
            return CaptchaVerifyResult.fail(key, "EXCEPTION", e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static String normalize(String provider) {
        return provider == null ? "" : provider.trim().toUpperCase(Locale.ROOT);
    }
}
