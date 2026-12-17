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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 腾讯云验证码（TCaptcha）服务端校验，TC3-HMAC-SHA256 签名。
 *
 * <p>前端 {@code new TencentCaptcha(appId, cb)} 成功后回调给出 {@code ticket / randstr}，
 * 前端拼成 JSON 作为 token；服务端调用 {@code DescribeCaptchaResult}，返回
 * {@code CaptchaCode=1} 即通过（其它码见腾讯云文档，如 7 签名校验失败、8 票据过期）。</p>
 *
 * <p>配置键：{@code secretId}、{@code secretKey}、{@code captchaAppId}（数字）、{@code appSecretKey}（必需）、
 * {@code endpoint}（可选，覆盖服务地址）、{@code region}（可选，默认空表示全局）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
@Spi({"tencent", "tcaptcha", "qcloud"})
public class TencentCaptchaVerifier implements CaptchaVerifier {

    /** 官方服务端校验地址 */
    static final String DEFAULT_ENDPOINT = "https://captcha.tencentcloudapi.com";

    /** 接口版本 */
    static final String API_VERSION = "2019-07-22";

    /** 接口动作 */
    static final String API_ACTION = "DescribeCaptchaResult";

    /** 签名服务名 */
    static final String SERVICE = "captcha";

    /** 服务商别名 */
    static final String PROVIDER = "tencent";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public CaptchaVerifyResult verify(CaptchaVerifyRequest request, CaptchaVerifyConfig config) {
        if (request == null || request.isEmpty()) {
            return CaptchaVerifyResult.fail(PROVIDER, "EMPTY_TOKEN", "请先完成人机验证");
        }
        String secretId = config.require("secretId");
        String secretKey = config.require("secretKey");
        String appSecretKey = config.require("appSecretKey");
        String appIdText = config.require("captchaAppId");
        long captchaAppId;
        try {
            captchaAppId = Long.parseLong(appIdText);
        } catch (NumberFormatException e) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_CONFIG", "腾讯云验证码 captchaAppId 必须是数字");
        }

        JsonNode token = VerifyHttp.parse(request.token());
        String ticket = VerifyHttp.text(token, "ticket");
        String randstr = VerifyHttp.text(token, "randstr");
        if (StringUtils.isBlank(ticket) || StringUtils.isBlank(randstr)) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_TOKEN", "人机验证凭证不完整（需要 ticket/randstr）");
        }

        String endpoint = config.getOrDefault(CaptchaVerifyConfig.KEY_ENDPOINT, DEFAULT_ENDPOINT);
        String host = hostOf(endpoint);
        String body = payload(captchaAppId, appSecretKey, ticket, randstr, request.clientIp());
        long timestamp = Instant.now().getEpochSecond();
        String date = DATE.format(Instant.ofEpochSecond(timestamp));
        String authorization = authorization(secretId, secretKey, host, body, timestamp, date);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-TC-Action", API_ACTION);
        headers.put("X-TC-Version", API_VERSION);
        headers.put("X-TC-Timestamp", String.valueOf(timestamp));
        String region = config.get("region");
        if (StringUtils.isNotBlank(region)) {
            headers.put("X-TC-Region", region);
        }
        headers.put("Authorization", authorization);

        VerifyHttp.Response response = VerifyHttp.post(endpoint, VerifyHttp.JSON, body, headers, config);
        if (!response.success()) {
            return VerifyHttp.httpFailure(PROVIDER, response);
        }
        JsonNode node = VerifyHttp.parse(response.body());
        JsonNode result = node == null ? null : node.get("Response");
        if (result == null || result.isMissingValue()) {
            return CaptchaVerifyResult.fail(PROVIDER, "BAD_RESPONSE", "人机验证服务返回内容无法解析");
        }
        JsonNode error = result.get("Error");
        if (error != null && !error.isMissingValue()) {
            return CaptchaVerifyResult.fail(PROVIDER, VerifyHttp.text(error, "Code"),
                    "人机验证服务调用失败：" + VerifyHttp.text(error, "Message"));
        }
        int captchaCode = result.get("CaptchaCode") == null ? -1 : result.get("CaptchaCode").toIntValue(-1);
        String captchaMsg = VerifyHttp.text(result, "CaptchaMsg");
        if (captchaCode == 1) {
            return CaptchaVerifyResult.ok(PROVIDER, String.valueOf(captchaCode), "人机验证通过");
        }
        return CaptchaVerifyResult.fail(PROVIDER, String.valueOf(captchaCode),
                "人机验证未通过" + (StringUtils.isBlank(captchaMsg) ? "" : "（" + captchaMsg + "）"));
    }

    /**
     * 组装请求体：CaptchaType=9 表示固定接入（与腾讯云文档一致），CaptchaAppId 必须是数字。
     *
     * @param captchaAppId  验证码应用 ID
     * @param appSecretKey  应用密钥
     * @param ticket        前端票据
     * @param randstr       前端随机串
     * @param userIp        用户 IP（可空）
     * @return JSON 请求体
     */
    private String payload(long captchaAppId, String appSecretKey, String ticket, String randstr, String userIp) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("CaptchaType", 9);
        params.put("Ticket", ticket);
        params.put("Randstr", randstr);
        if (StringUtils.isNotBlank(userIp)) {
            params.put("UserIp", userIp);
        } else {
            params.put("UserIp", "127.0.0.1");
        }
        params.put("CaptchaAppId", captchaAppId);
        params.put("AppSecretKey", appSecretKey);
        return com.chua.common.support.lang.json.Json.toJson(params);
    }

    /**
     * 生成 TC3-HMAC-SHA256 授权头。
     *
     * @param secretId  密钥 ID
     * @param secretKey 密钥
     * @param host      目标主机
     * @param body      请求体
     * @param timestamp 秒级时间戳
     * @param date      UTC 日期
     * @return 授权头值
     */
    private String authorization(String secretId, String secretKey, String host, String body,
                                 long timestamp, String date) {
        String canonicalRequest = "POST\n/\n\ncontent-type:application/json; charset=utf-8\nhost:" + host
                + "\n\ncontent-type;host\n" + hex(sha256(body));
        String scope = date + "/" + SERVICE + "/tc3_request";
        String stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + scope + "\n"
                + hex(sha256(canonicalRequest));
        byte[] secretDate = hmac(("TC3" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] secretService = hmac(secretDate, SERVICE);
        byte[] secretSigning = hmac(secretService, "tc3_request");
        String signature = hex(hmac(secretSigning, stringToSign));
        return "TC3-HMAC-SHA256 Credential=" + secretId + "/" + scope
                + ", SignedHeaders=content-type;host, Signature=" + signature;
    }

    /**
     * 从地址取主机名，取不到时回落官方域名。
     *
     * @param endpoint 服务地址
     * @return 主机名
     */
    private String hostOf(String endpoint) {
        try {
            String host = java.net.URI.create(endpoint).getHost();
            return StringUtils.isBlank(host) ? "captcha.tencentcloudapi.com" : host;
        } catch (RuntimeException e) {
            return "captcha.tencentcloudapi.com";
        }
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
