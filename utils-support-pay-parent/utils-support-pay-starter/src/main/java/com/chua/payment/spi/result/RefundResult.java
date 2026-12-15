package com.chua.payment.spi.result;

import java.math.BigDecimal;

/**
 * 退款结果（SPI 契约）。
 *
 * @param success 是否成功
 * @param refundNo 商户退款单号
 * @param tradeNo 渠道交易号
 * @param message 提示消息
 * @param refundAmount 退款金额
 * @param status 退款状态
 * @param rawResponse 渠道原始响应
 */
public record RefundResult(
        boolean success,
        String refundNo,
        String tradeNo,
        String message,
        BigDecimal refundAmount,
        String status,
        String rawResponse) {
}
