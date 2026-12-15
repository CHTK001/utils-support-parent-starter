package com.chua.payment.spi.result;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Map;

/**
 * 支付结果（SPI 契约）。
 *
 * @param success 是否成功
 * @param tradeNo 渠道交易号
 * @param message 提示消息
 * @param payUrl 支付跳转地址或扫码内容
 * @param launchType 拉起方式
 * @param formHtml 表单 HTML（网页支付）
 * @param body 响应体
 * @param sdkParams SDK 调起参数
 * @param paidAmount 实付金额
 * @param status 支付状态
 * @param rawResponse 渠道原始响应
 */
public record PaymentResult(
        boolean success,
        String tradeNo,
        String message,
        String payUrl,
        String launchType,
        String formHtml,
        String body,
        Map<String, Object> sdkParams,
        BigDecimal paidAmount,
        String status,
        String rawResponse) implements Serializable {

    /** 兼容构造：不带 SDK 参数与原始响应。 */
    public PaymentResult(boolean success, String tradeNo, String message, String payUrl,
                         String launchType, String formHtml, String body,
                         BigDecimal paidAmount, String status) {
        this(success, tradeNo, message, payUrl, launchType, formHtml, body, null, paidAmount, status, null);
    }

    private static final long serialVersionUID = 1L;
}
