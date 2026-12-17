package com.chua.captcha.verify.support;

import com.chua.captcha.verify.CaptchaVerifier;
import com.chua.captcha.verify.CaptchaVerifyConfig;
import com.chua.captcha.verify.CaptchaVerifyRequest;
import com.chua.captcha.verify.CaptchaVerifyResult;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 阿里云验证码 2.0（验证码 2023-03-05）服务端校验，ACS3-HMAC-SHA256 签名。
 *
 * <p>前端验证码组件回调给出 {@code captchaVerifyParam}（一段 JSON 串），服务端带 AccessKey
 * 调 {@code VerifyIntelligentCaptcha}，返回 {@code Result.VerifyResult=true} 即通过。
 * 该参数一次有效，重复校验会失败，因此业务侧只在真正需要放行的动作上校验一次。</p>
 *
 * <p>配置键：{@code accessKeyId}、{@code accessKeySecret}（必需，建议 RAM 子账号只授权验证码），
 * {@code sceneId}（可选）、{@code endpoint}（可选，默认 {@code https://captcha.cn-shanghai.aliyuncs.com}）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@Spi({"aliyun", "aliyun-captcha", "captcha2"})
public class AliyunCaptchaVerifier implements CaptchaVerifier {

    /** 默认服务地址（华东2 上海） */
    static final String DEFAULT_ENDPOINT = "https://captcha.cn-shanghai.aliyuncs.com";

    /** 接口版本 */
    static final String API_VERSION = "2023-03-05";

    /** 接口动作 */
    static final String API_ACTION = "VerifyIntelligentCaptcha";

    /** 签名算法 */
    static final String SIGN_ALGORITHM = "ACS3-HMAC-SHA256";

    /** 内容类型（参与签名，必须与实发一致） */
    static final String CONTENT_TYPE = "application/x-www-form-urlencoded";

    /** 服务商别名 */
    static final String PROVIDER = "aliyun";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public CaptchaVerifyResult verify(CaptchaVerifyRequest request, CaptchaVerifyConfig config) {
        if (request == null || request.isEmpty()) {
            return CaptchaVerifyResult.fail(PROVIDER, "EMPTY_TOKEN", "请先完成人机验证");
        }
        String accessKeyId = config.require("accessKeyId");
        String accessKeySecret = config.require("accessKeySecret");
        String endpoint = config.getOrDefault(CaptchaVerifyConfig.KEY_ENDPOINT, DEFAULT_ENDPOINT);
        URI uri = URI.create(endpoint);
        String host = uri.getHost() == null ? "captcha.cn-shanghai.aliyuncs.com" : uri.getHost();
        String path = StringUtils.isBlank(uri.getPath()) ? "/" : uri.getPath();

        Map<String, String> form = new LinkedHashMap<>();
        form.put("Action", API_ACTION);
        form.put("Version", API_VERSION);
        form.put("CaptchaVerifyParam", request.token());
        String sceneId = config.get("sceneId");
        if (StringUtils.isNotBlank(sceneId)) {
            form.put("SceneId", sceneId);
        }
        String body = VerifyHttp.formBody(form);
        String date = ZonedDateTime.now(ZoneOffset.UTC).format(DATE);
        String nonce = UUID.randomUUID().toString();
        String contentSha256 = hex(sha256(body));

        String signedHeaders = "content-type;host;x-acs-action;x-acs-content-sha256;x-acs-date;"
                + "x-acs-signature-nonce;x-acs-version";
        String canonicalHeaders = "content-type:" + CONTENT_TYPE + "\n"
                + "host:" + host + "\n"
                + "x-acs-action:" + API_ACTION + "\n"
                + "x-acs-content-sha256:" + contentSha256 + "\n"
                + "x-acs-date:" + date + "\n"
                + "x-acs-signature-nonce:" + nonce + "\n"
                + "x-acs-version:" + API_VERSION + "\n";
        String canonicalRequest = "POST\n" + path + "\n\n" + canonicalHeaders + "\n"
                + signedHeaders + "\n" + contentSha256;
        String stringToSign = SIGN_ALGORITHM + "\n" + hex(sha256(canonicalRequest));
        String signature = hex(hmac(accessKeySecret.getBytes(StandardCharsets.UTF_8), stringToSign));

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-acs-action", API_ACTION);
        headers.put("x-acs-version", API_VERSION);
        headers.put("x-acs-date", date);
        headers.put("x-acs-signature-nonce", nonce);
        headers.put("x-acs-content-sha256", contentSha256);
        headers.put("Authorization", SIGN_ALGORITHM + " Credential=" + accessKeyId
                + ",SignedHeaders=" + signedHeaders + ",Signature=" + signature);

        VerifyHttp.Response response = VerifyHttp.post(endpoint, CONTENT_TYPE, body, headers, config);
        if (!response.success()) {
            return VerifyHttp.httpFailure(PROVIDER, response);
        }
        JsonNode node = VerifyHttp.parse(response.body());
        if (node == null) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_RESPONSE", "人机验证服务返回内容无法解析");
        }
        String errorCode = VerifyHttp.text(node, "Code");
        if (StringUtils.isNotBlank(errorCode) && !"Success".equalsIgnoreCase(errorCode)) {
            return CaptchaVerifyResult.fail(PROVIDER, errorCode,
                    "人机验证服务调用失败：" + VerifyHttp.text(node, "Message"));
        }
        JsonNode result = node.get("Result");
        JsonNode verifyResult = result == null || result.isMissingValue() ? node : result;
        boolean passed = VerifyHttp.bool(verifyResult, "VerifyResult");
        String verifyCode = VerifyHttp.text(verifyResult, "VerifyCode");
        if (passed) {
            return CaptchaVerifyResult.ok(PROVIDER, StringUtils.isBlank(verifyCode) ? "PASS" : verifyCode, "人机验证通过");
        }
        return CaptchaVerifyResult.fail(PROVIDER, StringUtils.isBlank(verifyCode) ? "FAIL" : verifyCode,
                "人机验证未通过" + (StringUtils.isBlank(verifyCode) ? "" : "（" + verifyCode + "）"));
    }

    private static byte[] sha256(String content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    private static byte[] hmac(byte[] key, String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
