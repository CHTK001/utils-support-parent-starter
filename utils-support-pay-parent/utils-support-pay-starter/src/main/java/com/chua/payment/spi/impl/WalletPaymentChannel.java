package com.chua.payment.spi.impl;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.QrCodeResult;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;

/**
 * 钱包通道 SPI 默认实现（utils 层契约形状）。
 *
 * <p>站内余额的真实变动（冻结、扣款、退款入账）仍归 spring 钱包业务模块；
 * 本实现只声明 WALLET/BALANCE 的通道形状与扫码令牌地址生成口径，
 * {@code pay/refund} 直接回报“需由钱包业务执行”，不伪造到账。</p>
 */
@Spi({"wallet"})
public class WalletPaymentChannel implements PaymentChannel {

    @Override
    public boolean supports(String channelType, String channelSubType) {
        return "WALLET".equalsIgnoreCase(channelType) && "BALANCE".equalsIgnoreCase(channelSubType);
    }

    @Override
    public QrCodeResult qrcode(PaymentChannelConfig channel, PaymentRequest request) {
        if (request.orderNo() == null || request.orderNo().isBlank()) {
            throw new IllegalArgumentException("钱包扫码必须提供订单号");
        }
        String baseUrl = channel.ext("qrBaseUrl", "");
        String codeUrl = baseUrl + "/qrcode/wallet/confirm?orderNo=" + request.orderNo();
        long expireAt = request.expireTime() != null
                ? request.expireTime().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                : System.currentTimeMillis() + 15 * 60 * 1000L;
        return new QrCodeResult(request.orderNo(), codeUrl, "WALLET", expireAt);
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        return new PaymentResult(false, null,
                "钱包余额支付需由 spring 钱包业务执行扣款，本 SPI 实现不直接动账",
                null, null, null, null, null, request.amount(), "FAILED", null);
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        return new PaymentResult(false, null, "钱包支付结果需由 spring 钱包业务查询",
                null, null, null, null, null, null, "FAILED", null);
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        return new RefundResult(false, request.refundNo(), request.tradeNo(),
                "钱包退款需由 spring 钱包业务执行入账", request.refundAmount(), "FAILED", null);
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        return new RefundResult(false, request.refundNo(), request.tradeNo(),
                "钱包退款结果需由 spring 钱包业务查询", request.refundAmount(), "FAILED", null);
    }
}
