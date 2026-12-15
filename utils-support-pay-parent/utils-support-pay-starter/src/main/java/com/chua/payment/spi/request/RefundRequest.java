package com.chua.payment.spi.request;

import java.math.BigDecimal;

/**
 * 退款请求（SPI 契约）。
 *
 * @param orderNo 商户订单号
 * @param userId 用户标识
 * @param tradeNo 渠道交易号
 * @param refundNo 商户退款单号
 * @param refundAmount 退款金额
 * @param totalAmount 订单总金额
 * @param reason 退款原因
 * @param notifyUrl 退款通知地址
 */
public record RefundRequest(
        String orderNo,
        Long userId,
        String tradeNo,
        String refundNo,
        BigDecimal refundAmount,
        BigDecimal totalAmount,
        String reason,
        String notifyUrl) {
}
