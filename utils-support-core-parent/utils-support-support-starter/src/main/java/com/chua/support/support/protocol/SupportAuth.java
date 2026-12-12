package com.chua.support.support.protocol;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 客户端身份认证材料：appkey 模式下每请求携带 appKey + 时间戳 + nonce + HMAC。
 *
 * <p>传输层加密（keylog）只保证机密性，不证明“对端是谁”——临时公钥谁都能拿，
 * 因此身份必须独立一层：客户端用与服务端共享的密钥对正文签名，服务端按
 * appKey 查共享密钥验签，并校验时间窗与 nonce 去重，同一请求重放第二次必拒。
 * 后续接 oauth 时以另一 {@code SupportAuthenticator} 实现替换本类即可，协议字段不变。</p>
 *
 * @param appKey    客户端标识（appkey 模式下即接入方代号）
 * @param timestamp 请求时刻（毫秒）
 * @param nonce     每请求随机数（十六进制），防重放
 * @param signature HMAC-SHA256 签名（十六进制），对 {@link #signContent} 计算
 */
public record SupportAuth(
        String appKey,
        long timestamp,
        String nonce,
        String signature
) {

    /** 签名算法。 */
    public static final String HMAC_ALGORITHM = "HmacSHA256";

    /** 默认允许时钟偏移窗口（毫秒）。超出窗口的请求直接拒绝，挡住延迟重放。 */
    public static final long DEFAULT_WINDOW_MILLIS = 5 * 60 * 1000L;

    /**
     * 紧凑构造器：归一字段。
     *
     * @throws IllegalArgumentException 字段非法时
     */
    public SupportAuth {
        if (appKey == null || appKey.isBlank()) {
            throw new IllegalArgumentException("appKey 不能为空");
        }
        appKey = appKey.trim();
        if (nonce == null || nonce.isBlank()) {
            throw new IllegalArgumentException("nonce 不能为空");
        }
        nonce = nonce.trim().toLowerCase(java.util.Locale.ROOT);
        signature = signature == null ? "" : signature.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 签名原文：appKey、时间戳、nonce 与请求正文摘要拼接，改任一要素签名即失效。
     *
     * @param payloadDigest 请求正文的 SHA-256 十六进制（可空，空按空串处理）
     * @return 签名原文
     */
    public String signContent(String payloadDigest) {
        return appKey + "|" + timestamp + "|" + nonce + "|" + (payloadDigest == null ? "" : payloadDigest);
    }

    /**
     * 用共享密钥计算签名原文的 HMAC-SHA256（十六进制）。
     *
     * @param secret      共享密钥原文
     * @param payloadDigest 请求正文摘要
     * @return 签名十六进制
     */
    public String sign(String secret, String payloadDigest) {
        return hmacHex(secret, signContent(payloadDigest));
    }

    /**
     * 构建一份已签名的认证材料（时间戳与 nonce 由调用方提供，便于测试确定）。
     *
     * @param appKey        客户端标识
     * @param secret        共享密钥
     * @param timestamp     请求时刻（毫秒）
     * @param nonce         随机数
     * @param payloadDigest 请求正文摘要
     * @return 已签名认证材料
     */
    public static SupportAuth signed(String appKey, String secret, long timestamp, String nonce, String payloadDigest) {
        SupportAuth unsigned = new SupportAuth(appKey, timestamp, nonce, "");
        return new SupportAuth(appKey, timestamp, nonce, unsigned.sign(secret, payloadDigest));
    }

    /**
     * 校验签名与时间窗（nonce 去重由服务端按 appKey+nonce 另行维护）。
     *
     * @param secret        服务端按 appKey 查到的共享密钥
     * @param payloadDigest 请求正文摘要
     * @param nowMillis     当前时刻（毫秒）
     * @param windowMillis  允许窗口（毫秒），小于等于 0 表示不校验时间
     * @return 校验通过返回 true
     */
    public boolean verify(String secret, String payloadDigest, long nowMillis, long windowMillis) {
        if (secret == null || secret.isBlank() || signature.isBlank()) {
            return false;
        }
        if (windowMillis > 0) {
            long delta;
            try {
                delta = Math.subtractExact(nowMillis, timestamp);
            } catch (ArithmeticException overflow) {
                return false;
            }
            if (delta == Long.MIN_VALUE || Math.abs(delta) > windowMillis) {
                return false;
            }
        }
        String expected = sign(secret, payloadDigest);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 计算 HMAC-SHA256 十六进制。
     *
     * @param secret 共享密钥原文
     * @param content 签名原文
     * @return 十六进制签名
     */
    public static String hmacHex(String secret, String content) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(Objects.requireNonNull(secret, "secret").getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(Objects.requireNonNull(content, "content").getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }
}
