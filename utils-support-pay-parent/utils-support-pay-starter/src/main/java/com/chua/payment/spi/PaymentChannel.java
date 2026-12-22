package com.chua.payment.spi;

import com.chua.payment.spi.QrCodeResult;
import com.chua.payment.spi.request.OrderCreateRequest;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.ChannelBalance;
import com.chua.payment.spi.result.OrderCreateResult;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;

/**
 * 支付通道 SPI（utils 层契约）。
 *
 * <p>spring 侧只消费本契约做订单编排、状态机与回调收口，不再持有渠道实现；
 * 各 IJPay 实现模块在本层注册别名，经 {@code ServiceProvider} 按名取用。
 * 钱包是默认实现：本契约不含站内余额业务，钱包余额变动仍归 spring 业务模块。</p>
 */
public interface PaymentChannel {

    /**
     * 是否支持该通道类型。
     *
     * @param channelType 通道类型
     * @param channelSubType 通道子类型
     * @return 支持则返回 true
     */
    boolean supports(String channelType, String channelSubType);

    /**
     * 预下单（创建渠道订单）。
     *
     * @param channel 通道配置
     * @param request 预下单请求
     * @return 预下单结果
     */
    default OrderCreateResult createOrder(PaymentChannelConfig channel, OrderCreateRequest request) {
        return new OrderCreateResult(true, request.orderNo(), null, null);
    }

    /**
     * 为待支付订单生成扫码内容（统一入口，钱包与第三方支付同契约）。
     *
     * @param channel 通道配置
     * @param request 支付请求
     * @return 二维码结果
     */
    default QrCodeResult qrcode(PaymentChannelConfig channel, PaymentRequest request) {
        throw new UnsupportedOperationException("该通道不支持扫码支付");
    }

    /**
     * 发起支付。
     *
     * @param channel 通道配置
     * @param request 支付请求
     * @return 支付结果
     */
    PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request);

    /**
     * 查询支付结果。
     *
     * @param channel 通道配置
     * @param orderNo 商户订单号
     * @return 查询结果
     */
    PaymentResult query(PaymentChannelConfig channel, String orderNo);

    /**
     * 关闭订单。
     *
     * @param channel 通道配置
     * @param orderNo 商户订单号
     * @return 关闭是否成功
     */
    default boolean close(PaymentChannelConfig channel, String orderNo) {
        return false;
    }

    /**
     * 申请退款。
     *
     * @param channel 通道配置
     * @param request 退款请求
     * @return 退款结果
     */
    RefundResult refund(PaymentChannelConfig channel, RefundRequest request);

    /**
     * 查询退款结果。
     *
     * @param channel 通道配置
     * @param request 退款请求
     * @return 退款查询结果
     */
    RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request);

    /**
     * 查询渠道账户余额（只读）。
     *
     * <p>用于管理后台查看「微信 / 支付宝等第三方渠道的商户资金账户余额」，与站内钱包
     * 余额无关。契约给出两种「无结果」语义，调用方据此区分：</p>
     * <ul>
     *   <li><b>默认实现</b>：该渠道未实现余额查询（如银联 / 京东 / QQ / PayPal），返回
     *       {@code supported=false}，调用方显示「该渠道暂不支持查询余额」；</li>
     *   <li>能力具备但上游拒绝或网络失败：实现应返回 {@code supported=true, success=false}
     *       并在 {@code message} 给出可读原因。</li>
     * </ul>
     *
     * <p>新增渠道实现时，只要上游有余额接口就覆写本方法；余额属于资金信息，
     * 默认实现不应伪造任何数字。</p>
     *
     * @param channel 通道配置（含商户号、私钥、证书与扩展配置）
     * @return 余额查询结果
     */
    default ChannelBalance queryBalance(PaymentChannelConfig channel) {
        return ChannelBalance.unsupported(channel == null ? null : channel.channelType(),
                "该渠道暂不支持查询账户余额");
    }
}
