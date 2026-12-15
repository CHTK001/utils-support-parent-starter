package com.chua.pay.paypal.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;
import com.ijpay.core.IJPayHttpResponse;
import com.ijpay.paypal.PayPalApi;
import com.ijpay.paypal.PayPalApiConfig;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/**
 * PayPal IJPay 实现：Orders API 创建订单、捕获与退款。
 *
 * <p>渠道配置口径：{@code appId} 放 Client ID，{@code apiKey} 放 Secret，
 * {@code sandboxMode=1} 走沙箱。币种默认 USD（配置 {@code extConfig.currency} 可覆盖）。</p>
 */
@Spi({"paypal"})
public class PayPalPaymentChannel implements PaymentChannel {

    private static final Set<String> SUB_TYPES = Set.of("WEB", "H5", "APP", "JSAPI");

    @Override
    public boolean supports(String channelType, String channelSubType) {
        return "PAYPAL".equalsIgnoreCase(channelType)
                && (channelSubType == null || SUB_TYPES.contains(channelSubType.toUpperCase()));
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        try {
            PayPalApiConfig config = apiConfig(channel);
            String currency = currencyOf(channel, request);
            String body = "{"
                    + "\"intent\":\"CAPTURE\","
                    + "\"purchase_units\":[{"
                    + "\"reference_id\":\"" + escape(request.orderNo()) + "\","
                    + "\"description\":\"" + escape(firstText(request.subject(), request.body(), "PayPal")) + "\","
                    + "\"amount\":{\"currency_code\":\"" + currency + "\",\"value\":\"" + amountText(request.amount()) + "\"}"
                    + "}],"
                    + "\"application_context\":{"
                    + (channel.returnUrl() != null && !channel.returnUrl().isBlank()
                            ? "\"return_url\":\"" + escape(channel.returnUrl()) + "\"," : "")
                    + (request.notifyUrl() != null && !request.notifyUrl().isBlank()
                            ? "\"cancel_url\":\"" + escape(request.notifyUrl()) + "\"" : "")
                    + "}}";
            IJPayHttpResponse response = PayPalApi.createOrder(config, body);
            String responseBody = response.getBody();
            String orderId = extractJson(responseBody, "id");
            String approveUrl = extractApproveUrl(responseBody);
            boolean ok = response.getStatus() >= 200 && response.getStatus() < 300;
            return new PaymentResult(ok, orderId,
                    extractJson(responseBody, "message") != null ? extractJson(responseBody, "message") : extractJson(responseBody, "status"),
                    approveUrl, "WEB", null, responseBody, null, request.amount(),
                    ok ? "PAYING" : "FAILED", responseBody);
        } catch (Exception e) {
            return fail("PayPal支付失败: " + e.getMessage());
        }
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "PayPal查单订单号不能为空");
        try {
            IJPayHttpResponse response = PayPalApi.queryOrder(apiConfig(channel), orderNo);
            String body = response.getBody();
            String status = extractJson(body, "status");
            boolean success = "COMPLETED".equals(status);
            BigDecimal amount = parseAmount(extractJson(body, "value"));
            return new PaymentResult(success, extractJson(body, "id"), status,
                    null, null, null, body, null, amount,
                    success ? "SUCCESS" : status, body);
        } catch (Exception e) {
            return fail("PayPal查单失败: " + e.getMessage());
        }
    }

    @Override
    public boolean close(PaymentChannelConfig channel, String orderNo) {
        // PayPal Orders 无关单语义：未捕获订单直接作废不单独处理，返回 false 表示不支持关闭。
        return false;
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.tradeNo(), "PayPal退款需要渠道交易号(capture id)");
        try {
            String currency = currencyOf(channel, null);
            String body = "{\"amount\":{\"currency_code\":\"" + currency + "\",\"value\":\""
                    + amountText(request.refundAmount()) + "\"}}";
            IJPayHttpResponse response = PayPalApi.refund(apiConfig(channel), request.tradeNo(), body);
            String responseBody = response.getBody();
            boolean ok = response.getStatus() >= 200 && response.getStatus() < 300;
            return new RefundResult(ok, request.refundNo(), extractJson(responseBody, "id"),
                    extractJson(responseBody, "status"), request.refundAmount(),
                    ok ? "PROCESSING" : "FAILED", responseBody);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "PayPal退款失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        }
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "PayPal退款查询需要退款单号(refund id)");
        try {
            IJPayHttpResponse response = PayPalApi.refundQuery(apiConfig(channel), request.refundNo());
            String body = response.getBody();
            String status = extractJson(body, "status");
            return new RefundResult(status != null, request.refundNo(), extractJson(body, "id"),
                    status, request.refundAmount(), status, body);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "PayPal退款查询失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        }
    }

    private PayPalApiConfig apiConfig(PaymentChannelConfig channel) {
        PayPalApiConfig config = new PayPalApiConfig();
        String clientId = firstText(channel.appId(), channel.ext("clientId", null));
        String secret = firstText(channel.apiKey(), channel.ext("secret", null), channel.privateKey());
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("PayPal Client ID不能为空");
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("PayPal Secret不能为空");
        }
        config.setClientId(clientId);
        config.setSecret(secret);
        config.setSandBox(channel.sandbox());
        String domain = channel.ext("domain", null);
        if (domain != null && !domain.isBlank()) {
            config.setDomain(domain);
        }
        return config;
    }

    private String currencyOf(PaymentChannelConfig channel, PaymentRequest request) {
        String currency = channel.ext("currency", null);
        if (currency != null && !currency.isBlank()) {
            return currency.trim().toUpperCase();
        }
        if (request != null && request.currency() != null && !request.currency().isBlank()) {
            return request.currency().trim().toUpperCase();
        }
        return "USD";
    }

    private PaymentResult fail(String message) {
        return new PaymentResult(false, null, message, null, null, null, null, null, null, "FAILED", null);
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

    private static String escape(String text) {
        return text == null ? "" : text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String require(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }

    private static String extractApproveUrl(String body) {
        if (body == null) {
            return null;
        }
        int index = body.indexOf("\"rel\":\"approve\"");
        if (index < 0) {
            return null;
        }
        int hrefIndex = body.indexOf("\"href\"", index);
        if (hrefIndex < 0) {
            return null;
        }
        int colon = body.indexOf(':', hrefIndex);
        int start = colon + 1;
        while (start < body.length() && Character.isWhitespace(body.charAt(start))) {
            start++;
        }
        if (start >= body.length() || body.charAt(start) != '"') {
            return null;
        }
        int end = body.indexOf('"', start + 1);
        return end < 0 ? null : body.substring(start + 1, end);
    }

    private static String extractJson(String body, String key) {
        if (body == null) {
            return null;
        }
        String marker = "\"" + key + "\"";
        int index = body.indexOf(marker);
        if (index < 0) {
            return null;
        }
        int colon = body.indexOf(':', index + marker.length());
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < body.length() && Character.isWhitespace(body.charAt(start))) {
            start++;
        }
        if (start >= body.length()) {
            return null;
        }
        if (body.charAt(start) == '"') {
            int end = body.indexOf('"', start + 1);
            return end < 0 ? null : body.substring(start + 1, end);
        }
        int end = start;
        while (end < body.length() && ",}] \t\r\n".indexOf(body.charAt(end)) < 0) {
            end++;
        }
        return body.substring(start, end);
    }
}
