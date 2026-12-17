package com.chua.captcha.verify;

/**
 * 登录验证 SPI：图形验证码与动态口令（TOTP）的服务端校验实现。
 *
 * <p>与 {@link CaptchaVerifier}（第三方人机验证）并列，由门户 {@link Verifications} 统一调度。
 * 实现必须无状态、可无参构造；答案存储、密钥等由 {@link VerificationConfig} 传入。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public interface LoginVerification {

    /**
     * 验证类型别名（小写，与索引一致）：{@code graphical} / {@code totp}。
     *
     * @return 类型
     */
    String type();

    /**
     * 执行校验。
     *
     * @param request 验证请求
     * @param config  验证配置
     * @return 校验结果
     */
    CaptchaVerifyResult verify(VerificationRequest request, VerificationConfig config);
}
