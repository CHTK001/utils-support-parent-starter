package com.chua.captcha.verify;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第三方验证码校验门户测试。
 *
 * <p>只替换外部不可控依赖（四家服务商的真实接口），用本机 HTTP 桩承接请求；
 * 门户解析、配置读取、签名计算、结果判定全部走真实实现，断言落在业务结论上。</p>
 *
 * @author CH
 * @since 4.0.0
 */
class CaptchaVerifiersTest {

    private HttpServer server;

    private final AtomicInteger requests = new AtomicInteger();

    private final AtomicReference<String> lastPath = new AtomicReference<>("");

    private final AtomicReference<String> lastBody = new AtomicReference<>("");

    private final AtomicReference<Map<String, String>> lastHeaders = new AtomicReference<>(Map.of());

    private final AtomicReference<Integer> lastStatus = new AtomicReference<>(200);

    private final AtomicReference<String> lastResponse = new AtomicReference<>("{}");

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            lastPath.set(exchange.getRequestURI().getPath());
            Map<String, String> headers = new LinkedHashMap<>();
            exchange.getRequestHeaders().forEach((name, values) ->
                    headers.put(name.toLowerCase(Locale.ROOT), values.isEmpty() ? "" : values.getFirst()));
            lastHeaders.set(headers);
            lastBody.set(readAll(exchange.getRequestBody()));
            byte[] body = lastResponse.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(lastStatus.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static String readAll(InputStream input) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        input.transferTo(buffer);
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private String endpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/validate";
    }

    @Test
    void extensionsListFourProviders() {
        java.util.Set<String> extensions = CaptchaVerifiers.extensions();
        assertTrue(extensions.contains("ALIYUN"), "缺少阿里云实现: " + extensions);
        assertTrue(extensions.contains("GEETEST"), "缺少极验实现: " + extensions);
        assertTrue(extensions.contains("TENCENT"), "缺少腾讯云实现: " + extensions);
        assertTrue(extensions.contains("TURNSTILE"), "缺少 Turnstile 实现: " + extensions);
        assertTrue(CaptchaVerifiers.supports("gt4"));
        assertTrue(CaptchaVerifiers.supports("tcaptcha"));
        assertFalse(CaptchaVerifiers.supports("unknown-provider"));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> CaptchaVerifiers.get("unknown-provider"));
        assertTrue(error.getMessage().contains("已注册"));
    }

    @Test
    void emptyTokenFailsWithoutCallingProvider() {
        CaptchaVerifyResult result = CaptchaVerifiers.verify("turnstile",
                CaptchaVerifyRequest.of("  "), CaptchaVerifyConfig.of(Map.of("secretKey", "s")));
        assertFalse(result.success());
        assertEquals("EMPTY_TOKEN", result.code());
        assertEquals(0, requests.get());
    }

    @Test
    void unsupportedProviderFailsWithReadableCode() {
        CaptchaVerifyResult result = CaptchaVerifiers.verify("middle-earth",
                CaptchaVerifyRequest.of("token"), CaptchaVerifyConfig.empty());
        assertFalse(result.success());
        assertEquals("UNSUPPORTED", result.code());
    }

    @Test
    void turnstilePassesWhenSiteverifyReturnsSuccess() {
        lastResponse.set("{\"success\":true,\"hostname\":\"example.com\"}");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("turnstile",
                new CaptchaVerifyRequest("cf-token", "10.0.0.8"),
                CaptchaVerifyConfig.of(Map.of("secretKey", "turnstile-secret",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertTrue(result.success());
        assertEquals("turnstile", result.provider());
        assertEquals("secret=turnstile-secret&response=cf-token&remoteip=10.0.0.8", lastBody.get());
        assertEquals("/validate", lastPath.get());
    }

    @Test
    void turnstileFailsWithErrorCodesInMessage() {
        lastResponse.set("{\"success\":false,\"error-codes\":[\"timeout-or-duplicate\"]}");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("turnstile",
                CaptchaVerifyRequest.of("expired-token"),
                CaptchaVerifyConfig.of(Map.of("secretKey", "s",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertTrue(result.message().contains("timeout-or-duplicate"));
    }

    @Test
    void geetestSignsLotNumberWithCaptchaKey() {
        lastResponse.set("{\"result\":\"success\",\"reason\":\"\"}");
        String token = "{\"lot_number\":\"lot-1\",\"captcha_output\":\"out-1\","
                + "\"pass_token\":\"pass-1\",\"gen_time\":\"1700000000\"}";
        CaptchaVerifyResult result = CaptchaVerifiers.verify("geetest",
                CaptchaVerifyRequest.of(token),
                CaptchaVerifyConfig.of(Map.of("captchaKey", "gt-key",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertTrue(result.success());
        Map<String, String> form = parseForm(lastBody.get());
        assertEquals("lot-1", form.get("lot_number"));
        assertEquals("out-1", form.get("captcha_output"));
        assertEquals("pass-1", form.get("pass_token"));
        assertEquals("1700000000", form.get("gen_time"));
        assertEquals(com.chua.common.support.utils.DigestUtils.hmacSha256("lot-1", "gt-key"), form.get("sign_token"));
    }

    @Test
    void geetestFailsWhenProviderRejects() {
        lastResponse.set("{\"result\":\"fail\",\"reason\":\"invalid sign_token\"}");
        String token = "{\"lot_number\":\"lot-1\",\"captcha_output\":\"out-1\","
                + "\"pass_token\":\"pass-1\",\"gen_time\":\"1700000000\"}";
        CaptchaVerifyResult result = CaptchaVerifiers.verify("geetest",
                CaptchaVerifyRequest.of(token),
                CaptchaVerifyConfig.of(Map.of("captchaKey", "gt-key",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertTrue(result.message().contains("invalid sign_token"));
    }

    @Test
    void geetestRejectsIncompleteTokenWithoutCallingProvider() {
        CaptchaVerifyResult result = CaptchaVerifiers.verify("geetest",
                CaptchaVerifyRequest.of("{\"lot_number\":\"only-lot\"}"),
                CaptchaVerifyConfig.of(Map.of("captchaKey", "gt-key",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertEquals("BAD_TOKEN", result.code());
        assertEquals(0, requests.get());
    }

    @Test
    void tencentPassesWhenCaptchaCodeIsOne() {
        lastResponse.set("{\"Response\":{\"CaptchaCode\":1,\"CaptchaMsg\":\"OK\",\"RequestId\":\"r-1\"}}");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("tencent",
                new CaptchaVerifyRequest("{\"ticket\":\"t-1\",\"randstr\":\"@r1\"}", "10.0.0.9"),
                CaptchaVerifyConfig.of(Map.of(
                        "secretId", "AKID-test",
                        "secretKey", "sk-test",
                        "captchaAppId", "2099999999",
                        "appSecretKey", "app-secret",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertTrue(result.success());
        String authorization = lastHeaders.get().get("authorization");
        assertNotNull(authorization);
        assertTrue(authorization.startsWith("TC3-HMAC-SHA256 Credential=AKID-test/"));
        assertTrue(authorization.contains("SignedHeaders=content-type;host"));
        assertTrue(lastBody.get().contains("\"CaptchaAppId\":2099999999"));
        assertTrue(lastBody.get().contains("\"Ticket\":\"t-1\""));
        assertTrue(lastBody.get().contains("\"Randstr\":\"@r1\""));
    }

    @Test
    void tencentFailsWhenCaptchaCodeNotOne() {
        lastResponse.set("{\"Response\":{\"CaptchaCode\":8,\"CaptchaMsg\":\"ticket expired\",\"RequestId\":\"r-2\"}}");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("tencent",
                CaptchaVerifyRequest.of("{\"ticket\":\"t-1\",\"randstr\":\"@r1\"}"),
                CaptchaVerifyConfig.of(Map.of("secretId", "id", "secretKey", "key",
                        "captchaAppId", "1", "appSecretKey", "s",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertEquals("8", result.code());
        assertTrue(result.message().contains("ticket expired"));
    }

    @Test
    void aliyunPassesWhenVerifyResultTrue() {
        lastResponse.set("{\"RequestId\":\"ali-1\",\"Result\":{\"VerifyResult\":true,\"VerifyCode\":\"T001\"}}");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("aliyun",
                CaptchaVerifyRequest.of("{\"captchaVerifyParam\":\"param\"}"),
                CaptchaVerifyConfig.of(Map.of(
                        "accessKeyId", "LTAI-test",
                        "accessKeySecret", "ali-secret",
                        "sceneId", "scene-1",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertTrue(result.success());
        Map<String, String> form = parseForm(lastBody.get());
        assertEquals("VerifyIntelligentCaptcha", form.get("Action"));
        assertEquals("2023-03-05", form.get("Version"));
        assertEquals("{\"captchaVerifyParam\":\"param\"}", form.get("CaptchaVerifyParam"));
        assertEquals("scene-1", form.get("SceneId"));
        String authorization = lastHeaders.get().get("authorization");
        assertNotNull(authorization);
        assertTrue(authorization.startsWith("ACS3-HMAC-SHA256 Credential=LTAI-test,"));
        assertTrue(authorization.contains("SignedHeaders=content-type;host;x-acs-action;x-acs-content-sha256;"
                + "x-acs-date;x-acs-signature-nonce;x-acs-version"));
        assertTrue(lastHeaders.get().containsKey("x-acs-signature-nonce"));
    }

    @Test
    void aliyunFailsWhenVerifyResultFalse() {
        lastResponse.set("{\"Result\":{\"VerifyResult\":false,\"VerifyCode\":\"F001\"}}");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("aliyun",
                CaptchaVerifyRequest.of("token"),
                CaptchaVerifyConfig.of(Map.of("accessKeyId", "id", "accessKeySecret", "secret",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertEquals("F001", result.code());
    }

    @Test
    void httpErrorBecomesFailureInsteadOfException() {
        lastStatus.set(500);
        lastResponse.set("boom");
        CaptchaVerifyResult result = CaptchaVerifiers.verify("turnstile",
                CaptchaVerifyRequest.of("token"),
                CaptchaVerifyConfig.of(Map.of("secretKey", "s",
                        CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertEquals("HTTP_500", result.code());
    }

    @Test
    void missingCredentialBecomesReadableFailure() {
        CaptchaVerifyResult result = CaptchaVerifiers.verify("turnstile",
                CaptchaVerifyRequest.of("token"),
                CaptchaVerifyConfig.of(Map.of(CaptchaVerifyConfig.KEY_ENDPOINT, endpoint())));
        assertFalse(result.success());
        assertEquals("EXCEPTION", result.code());
        assertTrue(result.message().contains("secretKey"));
    }

    @Test
    void configReadsTypedValuesWithDefaults() {
        CaptchaVerifyConfig config = CaptchaVerifyConfig.of(Map.of(
                CaptchaVerifyConfig.KEY_CONNECT_TIMEOUT, "1234",
                CaptchaVerifyConfig.KEY_PROXY_PORT, "7897",
                "secretKey", " s "));
        assertEquals(1234, config.connectTimeout());
        assertEquals(8000, config.readTimeout());
        assertEquals(7897, config.proxyPort());
        assertEquals("s", config.get("secretKey"));
        assertTrue(config.has("secretKey"));
        assertFalse(config.has("captchaKey"));
        assertEquals(4, config.with("sceneId", "x").values().size());
        assertEquals(3, config.values().size());
        assertFalse(config.values().containsKey("sceneId"));
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("secretKey", "s");
        raw.put("absent", null);
        assertEquals(1, CaptchaVerifyConfig.of(raw).values().size(), "空值配置项应被忽略而不是抛 NPE");
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> form = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            int index = pair.indexOf('=');
            if (index < 0) {
                continue;
            }
            form.put(java.net.URLDecoder.decode(pair.substring(0, index), StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8));
        }
        return form;
    }
}
