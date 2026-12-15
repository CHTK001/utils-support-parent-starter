package com.chua.payment.spi;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Locale;

/**
 * 支付通道 SPI 门户：按渠道名取实现。
 *
 * <p>别名口径：微信 wx/wechat、支付宝 ali/alipay、银联 unionpay、京东 jd/jdpay、
 * PayPal paypal、QQ 钱包 qq。实现经各渠道 starter 的 {@code META-INF/extensions} 索引注册，
 * 本门户只负责解析与缺失显式失败，不做静默回落。</p>
 */
public final class PaymentChannels {

    private PaymentChannels() {
    }

    /** 已注册的全部支付通道别名（大写）。 */
    public static java.util.Set<String> extensions() {
        return ServiceProvider.of(PaymentChannel.class).getExtensions();
    }

    /** 按别名取通道实现，未注册抛明确异常。 */
    public static PaymentChannel get(String name) {
        String key = normalize(name);
        PaymentChannel channel = ServiceProvider.of(PaymentChannel.class).getExtension(key);
        if (channel == null) {
            throw new IllegalStateException("支付通道未注册: " + name + "，已注册: " + extensions());
        }
        return channel;
    }

    /** 按渠道类型/子类型取通道实现：先按类型别名，找不到再按子类型组合遍历。 */
    public static PaymentChannel channelOf(String channelType, String channelSubType) {
        String type = normalize(channelType);
        PaymentChannel channel = ServiceProvider.of(PaymentChannel.class).getExtension(type);
        if (channel != null && channel.supports(channelType, channelSubType)) {
            return channel;
        }
        for (PaymentChannel candidate : ServiceProvider.of(PaymentChannel.class).collect()) {
            if (candidate.supports(channelType, channelSubType)) {
                return candidate;
            }
        }
        throw new IllegalStateException("暂不支持的支付方式: " + channelType + "/" + channelSubType
                + "，已注册: " + extensions());
    }

    /** 是否已注册支持该渠道类型。 */
    public static boolean supports(String channelType, String channelSubType) {
        try {
            channelOf(channelType, channelSubType);
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private static String normalize(String name) {
        if (name == null) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
