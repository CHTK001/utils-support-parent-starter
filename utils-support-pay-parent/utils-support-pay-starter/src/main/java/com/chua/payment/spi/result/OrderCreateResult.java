package com.chua.payment.spi.result;

/**
 * 预下单结果（SPI 契约）。
 *
 * @param success 是否成功
 * @param orderNo 商户订单号
 * @param message 提示消息
 * @param rawResponse 渠道原始响应
 */
public record OrderCreateResult(
        boolean success,
        String orderNo,
        String message,
        String rawResponse) {
}
