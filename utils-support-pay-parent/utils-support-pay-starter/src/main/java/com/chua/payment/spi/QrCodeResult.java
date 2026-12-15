package com.chua.payment.spi;

/**
 * 待支付订单扫码内容（SPI 契约）。
 *
 * @param orderNo 订单号
 * @param codeUrl 扫码内容（钱包为一次性令牌确认地址，第三方为渠道二维码地址）
 * @param channel 通道类型
 * @param expireAt 过期时间戳（毫秒）
 */
public record QrCodeResult(
        String orderNo,
        String codeUrl,
        String channel,
        long expireAt) {
}
