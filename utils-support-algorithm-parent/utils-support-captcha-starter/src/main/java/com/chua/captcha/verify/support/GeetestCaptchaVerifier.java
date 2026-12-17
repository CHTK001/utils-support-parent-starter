package com.chua.captcha.verify.support;

import com.chua.captcha.verify.CaptchaVerifier;
import com.chua.captcha.verify.CaptchaVerifyConfig;
import com.chua.captcha.verify.CaptchaVerifyRequest;
import com.chua.captcha.verify.CaptchaVerifyResult;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.DigestUtils;
import com.chua.common.support.utils.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 极验 4 代（Geetest v4）服务端二次校验。
 *
 * <p>前端 {@code initGeetest4} 成功后回调给出 {@code lot_number / captcha_output / pass_token / gen_time}，
 * 前端把这些字段拼成 JSON 作为 token 交给本实现；服务端用私钥算出
 * {@code sign_token = HMAC-SHA256(lot_number, captcha_key)}，与其余四个参数一起
 * POST {@code https://api.geetest.com/validate}，返回 {@code result=success} 即通过。</p>
 *
 * <p>配置键：{@code captchaKey}（必需，极验后台的私钥）、{@code endpoint}（可选，覆盖服务地址）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@Spi({"geetest", "gt4"})
public class GeetestCaptchaVerifier implements CaptchaVerifier {

    /** 官方校验地址 */
    static final String DEFAULT_ENDPOINT = "https://api.geetest.com/validate";

    /** 服务商别名 */
    static final String PROVIDER = "geetest";

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public CaptchaVerifyResult verify(CaptchaVerifyRequest request, CaptchaVerifyConfig config) {
        if (request == null || request.isEmpty()) {
            return CaptchaVerifyResult.fail(PROVIDER, "EMPTY_TOKEN", "请先完成人机验证");
        }
        String captchaKey = config.require("captchaKey");
        String endpoint = config.getOrDefault(CaptchaVerifyConfig.KEY_ENDPOINT, DEFAULT_ENDPOINT);

        JsonNode token = VerifyHttp.parse(request.token());
        String lotNumber = VerifyHttp.text(token, "lot_number");
        String captchaOutput = VerifyHttp.text(token, "captcha_output");
        String passToken = VerifyHttp.text(token, "pass_token");
        String genTime = VerifyHttp.text(token, "gen_time");
        if (StringUtils.isBlank(lotNumber) || StringUtils.isBlank(captchaOutput)
                || StringUtils.isBlank(passToken) || StringUtils.isBlank(genTime)) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_TOKEN",
                    "人机验证凭证不完整（需要 lot_number/captcha_output/pass_token/gen_time）");
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("lot_number", lotNumber);
        form.put("captcha_output", captchaOutput);
        form.put("pass_token", passToken);
        form.put("gen_time", genTime);
        form.put("sign_token", DigestUtils.hmacSha256(lotNumber, captchaKey));

        VerifyHttp.Response response = VerifyHttp.post(endpoint, VerifyHttp.FORM,
                VerifyHttp.formBody(form), null, config);
        if (!response.success()) {
            return VerifyHttp.httpFailure(PROVIDER, response);
        }
        JsonNode node = VerifyHttp.parse(response.body());
        if (node == null) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_RESPONSE", "人机验证服务返回内容无法解析");
        }
        String result = VerifyHttp.text(node, "result");
        if ("success".equalsIgnoreCase(result)) {
            return CaptchaVerifyResult.ok(PROVIDER, "success", "人机验证通过");
        }
        String reason = VerifyHttp.text(node, "reason");
        return CaptchaVerifyResult.fail(PROVIDER, StringUtils.isBlank(result) ? "FAIL" : result,
                "人机验证未通过" + (StringUtils.isBlank(reason) ? "" : "（" + reason + "）"));
    }
}
