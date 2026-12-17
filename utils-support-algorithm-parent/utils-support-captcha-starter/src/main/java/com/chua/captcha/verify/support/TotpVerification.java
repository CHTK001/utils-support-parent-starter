package com.chua.captcha.verify.support;

import com.chua.captcha.verify.CaptchaVerifyResult;
import com.chua.captcha.verify.LoginVerification;
import com.chua.captcha.verify.VerificationConfig;
import com.chua.captcha.verify.VerificationRequest;
import com.chua.common.support.lang.algorithm.crypto.Base32;
import com.chua.common.support.lang.algorithm.otp.DefaultTotpGenerator;
import com.chua.common.support.lang.algorithm.otp.TotpGenerator;
import com.chua.common.support.spi.annotations.Spi;

/**
 * 动态口令（TOTP，RFC 6238）服务端校验。
 *
 * <p>与 Google/Microsoft Authenticator 等验证器 App 同一套算法：调用方从用户资料取出
 * Base32 密钥（{@link VerificationRequest#secret()}），这里用
 * {@link DefaultTotpGenerator} 比对当前时间窗，并按 {@code totpWindow}（默认 2）
 * 容忍前后时间窗，吸收手机时钟偏差。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@Spi({"totp", "authenticator"})
public class TotpVerification implements LoginVerification {

    /** 类型别名 */
    static final String TYPE = "totp";

    /** 默认容差窗口数（前后各 2 个 30 秒窗） */
    static final int DEFAULT_WINDOW = 2;

    /** 默认时间步长（秒） */
    static final int DEFAULT_STEP_SECONDS = 30;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public CaptchaVerifyResult verify(VerificationRequest request, VerificationConfig config) {
        if (request == null || !request.hasCode()) {
            return CaptchaVerifyResult.fail(TYPE, "EMPTY_CODE", "请输入动态口令");
        }
        if (request.secret().isEmpty()) {
            return CaptchaVerifyResult.fail(TYPE, "SECRET_MISSING", "账号未绑定动态口令");
        }
        TotpGenerator generator;
        try {
            generator = new DefaultTotpGenerator(Base32.decode(request.secret()));
        } catch (RuntimeException e) {
            return CaptchaVerifyResult.fail(TYPE, "BAD_SECRET", "动态口令密钥无效");
        }
        String submitted = request.code();
        if (generator.verify(submitted)) {
            return CaptchaVerifyResult.ok(TYPE, "PASS", "动态口令通过");
        }
        int window = config == null ? DEFAULT_WINDOW : config.getInt(VerificationConfig.KEY_TOTP_WINDOW, DEFAULT_WINDOW);
        int stepSeconds = config == null
                ? DEFAULT_STEP_SECONDS
                : config.getInt(VerificationConfig.KEY_TOTP_STEP_SECONDS, DEFAULT_STEP_SECONDS);
        long step = Math.max(1, stepSeconds) * 1000L;
        long now = System.currentTimeMillis();
        for (int i = 1; i <= Math.max(0, window); i++) {
            if (generator.at(now - i * step).equals(submitted) || generator.at(now + i * step).equals(submitted)) {
                return CaptchaVerifyResult.ok(TYPE, "PASS", "动态口令通过");
            }
        }
        return CaptchaVerifyResult.fail(TYPE, "MISMATCH", "动态口令不正确或已过期");
    }
}
