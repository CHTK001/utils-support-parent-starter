package com.chua.captcha.verify.support;

import com.chua.captcha.verify.CaptchaCodeStore;
import com.chua.captcha.verify.CaptchaVerifyResult;
import com.chua.captcha.verify.LoginVerification;
import com.chua.captcha.verify.VerificationConfig;
import com.chua.captcha.verify.VerificationRequest;
import com.chua.common.support.spi.annotations.Spi;

/**
 * 图形验证码服务端校验。
 *
 * <p>服务端签发验证码时把答案存进 {@link CaptchaCodeStore}（key 回传客户端）；
 * 登录时客户端回传 key 与用户输入的文本，这里从存储取答案比对，通过后删除答案，
 * 避免同一张验证码被反复使用。答案不随图片下发，客户端拿不到正确答案。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@Spi({"graphical", "image", "captcha"})
public class GraphicalVerification implements LoginVerification {

    /** 类型别名 */
    static final String TYPE = "graphical";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public CaptchaVerifyResult verify(VerificationRequest request, VerificationConfig config) {
        if (request == null || !request.hasCode()) {
            return CaptchaVerifyResult.fail(TYPE, "EMPTY_CODE", "请输入图形验证码");
        }
        if (request.key().isEmpty()) {
            return CaptchaVerifyResult.fail(TYPE, "EMPTY_KEY", "验证码已失效，请刷新后重试");
        }
        CaptchaCodeStore store = config == null ? null : config.store();
        if (store == null) {
            return CaptchaVerifyResult.fail(TYPE, "STORE_MISSING", "验证码存储未配置");
        }
        String expected = store.get(request.key());
        if (expected == null) {
            return CaptchaVerifyResult.fail(TYPE, "EXPIRED", "验证码已过期，请刷新后重试");
        }
        if (!expected.equalsIgnoreCase(request.code())) {
            return CaptchaVerifyResult.fail(TYPE, "MISMATCH", "验证码不正确");
        }
        store.remove(request.key());
        return CaptchaVerifyResult.ok(TYPE, "PASS", "验证码通过");
    }
}
