package com.chua.payment.spi;

import java.util.Map;

/**
 * 支付通道配置（SPI 契约，不含商户业务实体）。
 *
 * <p>字段口径对应 spring 侧商户渠道台账：渠道类型/子类型、应用 ID、商户号、密钥、证书、
 * 沙箱位、回调地址与扩展配置。密钥在此为已解密明文，由调用方负责保管与脱敏展示。</p>
 *
 * @param channelId 渠道标识（可空）
 * @param merchantId 商户标识（可空）
 * @param channelType 渠道类型，如 WECHAT、ALIPAY、QQ、UNIONPAY、JDPAY、PAYPAL、WALLET
 * @param channelSubType 渠道子类型，如 NATIVE、JSAPI、WEB、WAP、APP
 * @param appId 应用 ID
 * @param merchantNo 商户号
 * @param apiKey API 密钥或 APIv3 密钥
 * @param privateKey 应用私钥、商户私钥或 PEM 文本
 * @param publicKey 支付宝公钥、PayPal 公钥或平台公钥
 * @param certPath 证书路径或证书文本
 * @param sandboxMode 沙箱位：1 表示沙箱环境
 * @param notifyUrl 异步通知地址
 * @param returnUrl 同步跳转地址
 * @param extConfig 扩展配置（网关、字符集、超时、路由目标等）
 */
public record PaymentChannelConfig(
        Long channelId,
        Long merchantId,
        String channelType,
        String channelSubType,
        String appId,
        String merchantNo,
        String apiKey,
        String privateKey,
        String publicKey,
        String certPath,
        Integer sandboxMode,
        String notifyUrl,
        String returnUrl,
        Map<String, Object> extConfig) {

    public PaymentChannelConfig {
        extConfig = extConfig == null ? Map.of() : Map.copyOf(extConfig);
    }

    /** 扩展配置文本取值（缺失或非文本回落缺省）。 */
    public String ext(String key, String fallback) {
        Object value = extConfig.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    /** 沙箱位判定：与 spring 台账同口径，1 为沙箱。 */
    public boolean sandbox() {
        return sandboxMode != null && sandboxMode == 1;
    }
}
