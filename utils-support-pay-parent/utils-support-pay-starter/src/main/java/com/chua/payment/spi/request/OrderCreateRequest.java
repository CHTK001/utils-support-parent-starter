package com.chua.payment.spi.request;

import java.math.BigDecimal;

/**
 * 预下单请求（SPI 契约）。
 *
 * @param orderNo 商户订单号
 * @param userId 用户标识
 * @param amount 订单金额
 * @param subject 订单主题
 * @param body 订单描述
 * @param currency 币种
 * @param attach 附加数据
 */
public record OrderCreateRequest(
        String orderNo,
        Long userId,
        BigDecimal amount,
        String subject,
        String body,
        String currency,
        String attach) {
}
