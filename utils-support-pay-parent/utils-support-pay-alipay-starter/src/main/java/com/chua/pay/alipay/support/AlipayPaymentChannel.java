package com.chua.pay.alipay.support;

import com.alipay.api.AlipayApiException;
import com.alipay.api.domain.AlipayFundAccountQueryModel;
import com.alipay.api.domain.AlipayTradeAppPayModel;
import com.alipay.api.domain.AlipayTradeCloseModel;
import com.alipay.api.domain.AlipayTradeFastpayRefundQueryModel;
import com.alipay.api.domain.AlipayTradePagePayModel;
import com.alipay.api.domain.AlipayTradePrecreateModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.domain.AlipayTradeRefundModel;
import com.alipay.api.domain.AlipayTradeWapPayModel;
import com.alipay.api.request.AlipayFundAccountQueryRequest;
import com.alipay.api.response.AlipayFundAccountQueryResponse;
import com.alipay.api.response.AlipayTradeAppPayResponse;
import com.alipay.api.response.AlipayTradeCloseResponse;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.alipay.api.response.AlipayTradePrecreateResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.ChannelBalance;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;
import com.ijpay.alipay.AliPayApi;
import com.ijpay.alipay.AliPayApiConfig;
import com.ijpay.alipay.AliPayApiConfigKit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/**
 * 支付宝 IJPay 实现：电脑网站、手机网站、APP 与当面付扫码。
 *
 * <p>IJPay 支付宝为静态 API + ThreadLocal 配置：每次调用先把通道配置放进
 * {@link AliPayApiConfigKit}，结束移除。沙箱位决定网关，{@code serverUrl}
 * 非空时优先用该地址；签名默认 RSA2。</p>
 *
 * <p><b>沙箱网关必须用 {@code openapi-sandbox.dl.alipaydev.com}</b>：旧域名
 * {@code openapi.alipaydev.com} 的证书已于 2026-06-05 过期（2026-12-17 复验仍过期，
 * 任何校验证书的客户端都会 `PKIX path validation failed`），而新域证书有效期到 2027-05-23，
 * 实测返回真实网关报文（{@code isv.invalid-app-id} 说明链路已通）。</p>
 */
@Spi({"ali", "alipay"})
public class AlipayPaymentChannel implements PaymentChannel {

    private static final Set<String> SUB_TYPES = Set.of("WEB", "WAP", "APP", "FACE_TO_FACE", "SANDBOX");

    /**
     * 沙箱网关：Alipay 已把沙箱迁到该域名，旧域名证书过期（详见类注释）。
     */
    private static final String SANDBOX_GATEWAY = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

    /**
     * 生产网关。
     */
    private static final String PRODUCTION_GATEWAY = "https://openapi.alipay.com/gateway.do";

    @Override
    public boolean supports(String channelType, String channelSubType) {
        return "ALIPAY".equalsIgnoreCase(channelType)
                && (channelSubType == null || SUB_TYPES.contains(channelSubType.toUpperCase()));
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        AliPayApiConfig config = apiConfig(channel);
        AliPayApiConfigKit.setThreadLocalAliPayApiConfig(config);
        try {
            String subType = channel.channelSubType() == null ? "WEB" : channel.channelSubType().toUpperCase();
            return switch (subType) {
                case "WAP" -> payWap(channel, request);
                case "APP", "SANDBOX_APP" -> payApp(channel, request);
                case "FACE_TO_FACE" -> payFace(channel, request);
                default -> payWeb(channel, request);
            };
        } catch (Exception e) {
            return fail("支付宝支付失败: " + e.getMessage());
        } finally {
            AliPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "支付宝查单订单号不能为空");
        AliPayApiConfig config = apiConfig(channel);
        AliPayApiConfigKit.setThreadLocalAliPayApiConfig(config);
        try {
            AlipayTradeQueryModel model = new AlipayTradeQueryModel();
            model.setOutTradeNo(orderNo);
            AlipayTradeQueryResponse response = AliPayApi.tradeQueryToResponse(model);
            boolean success = response.isSuccess();
            return new PaymentResult(success, response.getTradeNo(), messageOf(response),
                    null, null, null, response.getBody(), null,
                    parseAmount(response.getTotalAmount()), success ? "SUCCESS" : response.getTradeStatus(), response.getBody());
        } catch (Exception e) {
            return fail("支付宝查单失败: " + e.getMessage());
        } finally {
            AliPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public boolean close(PaymentChannelConfig channel, String orderNo) {
        AliPayApiConfig config = apiConfig(channel);
        AliPayApiConfigKit.setThreadLocalAliPayApiConfig(config);
        try {
            AlipayTradeCloseModel model = new AlipayTradeCloseModel();
            model.setOutTradeNo(orderNo);
            AlipayTradeCloseResponse response = AliPayApi.tradeCloseToResponse(model);
            return response.isSuccess();
        } catch (Exception e) {
            return false;
        } finally {
            AliPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "支付宝退款单号不能为空");
        AliPayApiConfig config = apiConfig(channel);
        AliPayApiConfigKit.setThreadLocalAliPayApiConfig(config);
        try {
            AlipayTradeRefundModel model = new AlipayTradeRefundModel();
            model.setOutTradeNo(request.orderNo());
            model.setTradeNo(request.tradeNo());
            model.setRefundAmount(amountText(request.refundAmount()));
            model.setRefundReason(request.reason());
            model.setOutRequestNo(request.refundNo());
            AlipayTradeRefundResponse response = AliPayApi.tradeRefundToResponse(model);
            return new RefundResult(response.isSuccess(), request.refundNo(), response.getTradeNo(),
                    messageOf(response), parseAmount(response.getRefundFee()),
                    response.isSuccess() ? "SUCCESS" : "FAILED", response.getBody());
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "支付宝退款失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        } finally {
            AliPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "支付宝退款查询单号不能为空");
        AliPayApiConfig config = apiConfig(channel);
        AliPayApiConfigKit.setThreadLocalAliPayApiConfig(config);
        try {
            AlipayTradeFastpayRefundQueryModel model = new AlipayTradeFastpayRefundQueryModel();
            model.setOutTradeNo(request.orderNo());
            model.setTradeNo(request.tradeNo());
            model.setOutRequestNo(request.refundNo());
            AlipayTradeFastpayRefundQueryResponse response = AliPayApi.tradeRefundQueryToResponse(model);
            return new RefundResult(response.isSuccess(), request.refundNo(), response.getTradeNo(),
                    messageOf(response), parseAmount(response.getRefundAmount()),
                    response.isSuccess() ? "SUCCESS" : "FAILED", response.getBody());
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "支付宝退款查询失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        } finally {
            AliPayApiConfigKit.removeApiConfig(config);
        }
    }

    /**
     * 查询支付宝商户资金账户余额（{@code alipay.fund.account.query}）。
     *
     * <p>该接口是「商户资金账户」口径，不是买家的支付宝余额；需要商户在开放平台申请
     * 资金账户查询权限，并在渠道扩展配置里给出账号标识：</p>
     * <ul>
     *   <li>{@code balanceAccountType}（必填）：资金账户类型，如 {@code ACCTRANS_ACCOUNT}、
     *       {@code ALIPAY_ACCOUNT}；</li>
     *   <li>{@code balanceAccountProductCode} / {@code accountSceneCode} / {@code merchantUserId} /
     *       {@code alipayUserId} / {@code alipayOpenId}：按上游要求选填。</li>
     * </ul>
     *
     * <p>这些参数随商户与账号形态变化，无法在代码里给出通用默认值——缺
     * {@code balanceAccountType} 时按「能力未开通」返回 {@code supported=false}，
     * 不空打上游（避免用错误参数换回签名/权限类误导性错误）。</p>
     */
    @Override
    public ChannelBalance queryBalance(PaymentChannelConfig channel) {
        String accountType = channel.ext("balanceAccountType", null);
        if (accountType == null || accountType.isBlank()) {
            return ChannelBalance.unsupported(channel.channelType(),
                    "未配置资金账户类型（extConfig.balanceAccountType），该渠道未开通余额查询");
        }
        try {
            AliPayApiConfig config = apiConfig(channel);
            AlipayFundAccountQueryModel model = new AlipayFundAccountQueryModel();
            model.setAccountType(accountType.trim());
            model.setAccountProductCode(channel.ext("balanceAccountProductCode", null));
            model.setAccountSceneCode(channel.ext("balanceAccountSceneCode", null));
            model.setMerchantUserId(channel.ext("balanceMerchantUserId", null));
            model.setAlipayUserId(channel.ext("balanceAlipayUserId", null));
            model.setAlipayOpenId(channel.ext("balanceAlipayOpenId", null));
            AlipayFundAccountQueryRequest request = new AlipayFundAccountQueryRequest();
            request.setBizModel(model);
            AlipayFundAccountQueryResponse response = config.getAliPayClient().execute(request);
            if (response == null) {
                return ChannelBalance.failed(channel.channelType(), "支付宝余额查询无响应", null);
            }
            if (!response.isSuccess()) {
                return ChannelBalance.failed(channel.channelType(),
                        "支付宝余额查询失败: " + messageOf(response), response.getBody());
            }
            return new ChannelBalance(true, true, channel.channelType(), "CNY",
                    parseAmount(response.getAvailableAmount()),
                    parseAmount(response.getFreezeAmount()),
                    parseAmount(response.getTotalAmount()),
                    "OK", response.getBody());
        } catch (AlipayApiException e) {
            return ChannelBalance.failed(channel.channelType(),
                    "支付宝余额查询失败: " + e.getMessage(), null);
        } catch (Exception e) {
            return ChannelBalance.failed(channel.channelType(),
                    "支付宝余额查询异常: " + e.getMessage(), null);
        }
    }

    private PaymentResult payWeb(PaymentChannelConfig channel, PaymentRequest request) throws AlipayApiException {
        AlipayTradePagePayModel model = new AlipayTradePagePayModel();
        fillCommon(model, request);
        model.setProductCode("FAST_INSTANT_TRADE_PAY");
        String notifyUrl = firstText(request.notifyUrl(), channel.notifyUrl());
        String returnUrl = firstText(request.returnUrl(), channel.returnUrl());
        String formHtml = AliPayApi.tradePage(model, notifyUrl, returnUrl);
        return new PaymentResult(true, null, null, null, "WEB", formHtml, null, null,
                request.amount(), "PAYING", formHtml);
    }

    private PaymentResult payWap(PaymentChannelConfig channel, PaymentRequest request) throws AlipayApiException {
        AlipayTradeWapPayModel model = new AlipayTradeWapPayModel();
        fillCommon(model, request);
        model.setProductCode("QUICK_WAP_WAY");
        String formHtml = AliPayApi.wapPayStr(model,
                firstText(request.notifyUrl(), channel.notifyUrl()),
                firstText(request.returnUrl(), channel.returnUrl()));
        return new PaymentResult(true, null, null, null, "WAP", formHtml, null, null,
                request.amount(), "PAYING", formHtml);
    }

    private PaymentResult payApp(PaymentChannelConfig channel, PaymentRequest request) throws AlipayApiException {
        AlipayTradeAppPayModel model = new AlipayTradeAppPayModel();
        fillCommon(model, request);
        AlipayTradeAppPayResponse response = AliPayApi.appPayToResponse(model,
                firstText(request.notifyUrl(), channel.notifyUrl()));
        String body = response.getBody();
        return new PaymentResult(response.isSuccess(), response.getTradeNo(), messageOf(response),
                body, "APP", null, body, null, request.amount(),
                response.isSuccess() ? "PAYING" : "FAILED", body);
    }

    private PaymentResult payFace(PaymentChannelConfig channel, PaymentRequest request) throws AlipayApiException {
        AlipayTradePrecreateModel model = new AlipayTradePrecreateModel();
        fillCommon(model, request);
        AlipayTradePrecreateResponse response = AliPayApi.tradePrecreatePayToResponse(model,
                firstText(request.notifyUrl(), channel.notifyUrl()));
        return new PaymentResult(response.isSuccess(), null, messageOf(response),
                response.getQrCode(), "FACE_TO_FACE", null, response.getBody(), null,
                request.amount(), response.isSuccess() ? "PAYING" : "FAILED", response.getBody());
    }

    private void fillCommon(Object model, PaymentRequest request) {
        require(request.orderNo(), "支付宝订单号不能为空");
        try {
            model.getClass().getMethod("setOutTradeNo", String.class).invoke(model, request.orderNo());
            model.getClass().getMethod("setTotalAmount", String.class).invoke(model, amountText(request.amount()));
            model.getClass().getMethod("setSubject", String.class).invoke(model,
                    request.subject() != null ? request.subject() : request.body());
            if (request.body() != null) {
                model.getClass().getMethod("setBody", String.class).invoke(model, request.body());
            }
            if (request.attach() != null) {
                model.getClass().getMethod("setPassbackParams", String.class).invoke(model, request.attach());
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("支付宝请求模型组装失败: " + e.getMessage(), e);
        }
    }

    private AliPayApiConfig apiConfig(PaymentChannelConfig channel) {
        // IJPay 的 build() 在内部用当前字段构造 DefaultAlipayClient：
        // 必须在 build 之前把 serviceUrl 等字段设好，build 之后再 set 不会重建客户端（实测报「serviceUrl 未被赋值」）。
        String serverUrl = channel.ext("serverUrl", null);
        String serviceUrl = serverUrl != null && !serverUrl.isBlank()
                ? serverUrl
                : channel.sandbox()
                    ? SANDBOX_GATEWAY
                    : PRODUCTION_GATEWAY;
        AliPayApiConfig config = AliPayApiConfig.builder()
                .setAppId(requireText(channel.appId(), "支付宝应用ID不能为空"))
                .setPrivateKey(requireText(channel.privateKey(), "支付宝应用私钥不能为空"))
                .setAliPayPublicKey(requireText(channel.publicKey(), "支付宝应用公钥不能为空"))
                .setCharset(channel.ext("charset", "UTF-8"))
                .setSignType(channel.ext("signType", "RSA2"))
                .setServiceUrl(serviceUrl);
        config.build();
        return config;
    }

    private PaymentResult fail(String message) {
        return new PaymentResult(false, null, message, null, null, null, null, null, null, "FAILED", null);
    }

    private static String messageOf(com.alipay.api.AlipayResponse response) {
        String subMsg = response == null ? null : response.getSubMsg();
        return subMsg != null ? subMsg : (response == null ? null : response.getMsg());
    }

    private static String amountText(BigDecimal amount) {
        return amount == null ? "0.00" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal parseAmount(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String require(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }

    private static String requireText(String value, String message) {
        return require(value, message);
    }
}
