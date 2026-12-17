package com.chua.captcha.verify.support;

import com.chua.captcha.verify.CaptchaVerifier;
import com.chua.captcha.verify.CaptchaVerifyConfig;
import com.chua.captcha.verify.CaptchaVerifyRequest;
import com.chua.captcha.verify.CaptchaVerifyResult;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cloudflare Turnstile 服务端校验（siteverify）。
 *
 * <p>前端用 sitekey 渲染 widget 拿到一次性 response token，服务端带 secret 调
 * {@code https://challenges.cloudflare.com/turnstile/v0/siteverify} 换取结论。
 * token 默认 5 分钟有效且只能成功校验一次。</p>
 *
 * <p>配置键：{@code secretKey}（必需）、{@code endpoint}（可选，覆盖服务地址供代理/测试使用）、
 * {@code proxyHost}/{@code proxyPort}（可选，境内出网需要代理时配置）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@Spi("turnstile")
public class TurnstileCaptchaVerifier implements CaptchaVerifier {

    /** 官方校验地址 */
    static final String DEFAULT_ENDPOINT = "https://challenges.cloudflare.com/turnstile/v0/siteverify";

    /** 服务商别名 */
    static final String PROVIDER = "turnstile";

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public CaptchaVerifyResult verify(CaptchaVerifyRequest request, CaptchaVerifyConfig config) {
        if (request == null || request.isEmpty()) {
            return CaptchaVerifyResult.fail(PROVIDER, "EMPTY_TOKEN", "请先完成人机验证");
        }
        String secretKey = config.require("secretKey");
        String endpoint = config.getOrDefault(CaptchaVerifyConfig.KEY_ENDPOINT, DEFAULT_ENDPOINT);

        Map<String, String> form = new LinkedHashMap<>();
        form.put("secret", secretKey);
        form.put("response", request.token());
        if (StringUtils.isNotBlank(request.clientIp())) {
            form.put("remoteip", request.clientIp());
        }
        VerifyHttp.Response response = VerifyHttp.post(endpoint, VerifyHttp.FORM,
                VerifyHttp.formBody(form), null, config);
        if (!response.success()) {
            return VerifyHttp.httpFailure(PROVIDER, response);
        }
        JsonNode node = VerifyHttp.parse(response.body());
        if (node == null) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_RESPONSE", "人机验证服务返回内容无法解析");
        }
        if (VerifyHttp.bool(node, "success")) {
            return CaptchaVerifyResult.ok(PROVIDER, "PASS", "人机验证通过");
        }
        JsonNode errors = node.get("error-codes");
        String codes = errors == null || errors.isMissingValue() ? "" : String.valueOf(errors.toStringValue());
        return CaptchaVerifyResult.fail(PROVIDER, StringUtils.isBlank(codes) ? "FAIL" : codes,
                "人机验证未通过" + (StringUtils.isBlank(codes) ? "" : "（" + codes + "）"));
    }
}
