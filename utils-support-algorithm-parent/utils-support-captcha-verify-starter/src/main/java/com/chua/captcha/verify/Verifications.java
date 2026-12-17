package com.chua.captcha.verify;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * 登录验证统一门户：图形验证码、动态口令（TOTP）与第三方人机验证共用入口。
 *
 * <p>类型别名：{@code graphical}（图形验证码，别名 {@code image}/{@code captcha}）/
 * {@code totp}（动态口令）/ {@code aliyun}、{@code geetest}、{@code tencent}、
 * {@code turnstile}（第三方人机验证）。前两类由 {@link LoginVerification} SPI 提供，
 * 第三方由 {@link CaptchaVerifier} SPI 提供，门户只做解析与统一失败语义。</p>
 *
 * <p>调用方（spring 侧）只需要一个入口 + 一份 {@link VerificationConfig}，
 * 不再分别依赖图形验证码存储、TOTP 算法与各服务商实现。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public final class Verifications {

    private Verifications() {
    }

    /**
     * 全部可用验证类型（本地验证 + 第三方服务商别名，大写）。
     *
     * @return 类型集合
     */
    public static Set<String> types() {
        Set<String> types = new TreeSet<>();
        types.addAll(ServiceProvider.of(LoginVerification.class).getExtensions());
        types.addAll(CaptchaVerifiers.extensions());
        return types;
    }

    /**
     * 是否支持该验证类型。
     *
     * @param type 类型别名
     * @return 支持返回 true
     */
    public static boolean supports(String type) {
        String key = normalize(type);
        if (key.isEmpty()) {
            return false;
        }
        return ServiceProvider.of(LoginVerification.class).getExtension(key) != null
                || CaptchaVerifiers.supports(type);
    }

    /**
     * 执行校验：本地验证类型走 {@link LoginVerification}，其它按第三方服务商处理。
     *
     * <p>空输入、未注册类型、存储缺失、服务商异常一律转成失败结果，调用方只看
     * {@link CaptchaVerifyResult#success()}。</p>
     *
     * @param type    验证类型别名（graphical / totp / aliyun / geetest / tencent / turnstile）
     * @param request 验证请求
     * @param config  验证配置（图形验证码答案存储、TOTP 参数、第三方密钥）
     * @return 校验结果
     */
    public static CaptchaVerifyResult verify(String type, VerificationRequest request, VerificationConfig config) {
        String key = normalize(type);
        if (request == null) {
            return CaptchaVerifyResult.fail(key, "EMPTY_REQUEST", "缺少验证参数");
        }
        VerificationConfig actualConfig = config == null ? new VerificationConfig(null, null) : config;
        LoginVerification local = ServiceProvider.of(LoginVerification.class).getExtension(key);
        if (local != null) {
            try {
                CaptchaVerifyResult result = local.verify(request, actualConfig);
                return result == null ? CaptchaVerifyResult.fail(key, "FAIL", "验证未返回结果") : result;
            } catch (RuntimeException e) {
                return CaptchaVerifyResult.fail(key, "EXCEPTION",
                        e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }
        if (CaptchaVerifiers.supports(type)) {
            return CaptchaVerifiers.verify(type,
                    new CaptchaVerifyRequest(request.token(), request.clientIp()), actualConfig.thirdParty());
        }
        return CaptchaVerifyResult.fail(key, "UNSUPPORTED", "不支持的验证类型: " + type);
    }

    private static String normalize(String type) {
        return type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
    }
}
