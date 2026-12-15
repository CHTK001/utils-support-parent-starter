package com.chua.payment.spi.request;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发起支付请求（SPI 契约）。
 *
 * @param orderNo 商户订单号
 * @param userId 用户标识
 * @param amount 支付金额
 * @param subject 支付主题
 * @param body 订单描述
 * @param notifyUrl 异步通知地址
 * @param returnUrl 同步跳转地址
 * @param currency 币种
 * @param expireTime 过期时间
 * @param payerOpenId 付款方 openId（JSAPI/小程序）
 * @param clientIp 客户端 IP
 * @param deviceId 设备标识
 * @param userAgent 用户 Agent
 * @param attach 附加数据
 */
public record PaymentRequest(
        String orderNo,
        Long userId,
        BigDecimal amount,
        String subject,
        String body,
        String notifyUrl,
        String returnUrl,
        String currency,
        LocalDateTime expireTime,
        String payerOpenId,
        String clientIp,
        String deviceId,
        String userAgent,
        String attach) {
}
