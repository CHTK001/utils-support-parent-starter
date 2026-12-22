package com.chua.pay.jdpay.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;
import com.ijpay.jdpay.JdPayApi;
import com.ijpay.jdpay.JdPayApiConfig;
import com.ijpay.jdpay.JdPayApiConfigKit;
import com.ijpay.jdpay.model.QueryOrderModel;
import com.ijpay.jdpay.model.RefundModel;
import com.ijpay.jdpay.model.UniOrderModel;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 京东支付 IJPay 实现：下单、查单、撤销与退款。
 *
 * <p>子类型口径：WEB（PC 收银台）、H5、APP。金额按元字符串传递给 IJPay 网关模型；
 * 商户号走 {@code merchantNo}，应用 ID 走 {@code appId}，RSA 私钥走 {@code privateKey}，
 * 平台公钥走 {@code publicKey}，DES 密钥走 {@code apiKey}。</p>
 */
@Spi({"jd", "jdpay"})
public class JdPayPaymentChannel implements PaymentChannel {

    /** 京东支付交易时间格式（不可变且线程安全，类级复用避免每次下单重解析） */
    private static final DateTimeFormatter TRADE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @Override
    public boolean supports(String channelType, String channelSubType) {
        return "JDPAY".equalsIgnoreCase(channelType)
                && (channelSubType == null || isSupportedSubType(channelSubType));
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        try {
            JdPayApiConfig config = apiConfig(channel);
            UniOrderModel model = UniOrderModel.builder()
                    .merchant(requireText(channel.merchantNo(), "京东支付商户号不能为空"))
                    .tradeNum(require(request.orderNo(), "京东支付订单号不能为空"))
                    .tradeName(truncate(firstText(request.subject(), request.body(), "京东支付"), 128))
                    .amount(amountText(request.amount()))
                    .currency("CNY")
                    .tradeTime(nowText())
                    .tradeType(tradeTypeOf(channel.channelSubType()))
                    .notifyUrl(firstText(request.notifyUrl(), channel.notifyUrl()))
                    .ip(firstText(request.clientIp(), "127.0.0.1"))
                    .device("WEB")
                    .build();
            JdPayApiConfigKit.setThreadLocalJdPayApiConfig(config);
            try {
                String response = JdPayApi.uniOrder(toJson(model));
                return parsePay(response, request, channel.channelSubType());
            } finally {
                JdPayApiConfigKit.removeApiConfig(config);
            }
        } catch (Exception e) {
            return fail("京东支付失败: " + e.getMessage());
        }
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "京东支付查单订单号不能为空");
        try {
            JdPayApiConfig config = apiConfig(channel);
            QueryOrderModel model = QueryOrderModel.builder()
                    .merchant(requireText(channel.merchantNo(), "京东支付商户号不能为空"))
                    .tradeNum(orderNo)
                    .build();
            JdPayApiConfigKit.setThreadLocalJdPayApiConfig(config);
            try {
                String response = JdPayApi.queryOrder(toJson(model));
                return parseQuery(response, orderNo);
            } finally {
                JdPayApiConfigKit.removeApiConfig(config);
            }
        } catch (Exception e) {
            return fail("京东支付查单失败: " + e.getMessage());
        }
    }

    @Override
    public boolean close(PaymentChannelConfig channel, String orderNo) {
        try {
            JdPayApiConfig config = apiConfig(channel);
            QueryOrderModel model = QueryOrderModel.builder()
                    .merchant(requireText(channel.merchantNo(), "京东支付商户号不能为空"))
                    .tradeNum(orderNo)
                    .build();
            JdPayApiConfigKit.setThreadLocalJdPayApiConfig(config);
            try {
                String response = JdPayApi.revoke(toJson(model));
                return response != null && (response.contains("\"success\":true") || response.contains("\"code\":\"0000\""));
            } finally {
                JdPayApiConfigKit.removeApiConfig(config);
            }
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "京东支付退款单号不能为空");
        try {
            JdPayApiConfig config = apiConfig(channel);
            RefundModel model = RefundModel.builder()
                    .merchant(requireText(channel.merchantNo(), "京东支付商户号不能为空"))
                    .tradeNum(request.refundNo())
                    .oTradeNum(request.orderNo())
                    .amount(amountText(request.refundAmount()))
                    .currency("CNY")
                    .tradeTime(nowText())
                    .notifyUrl(firstText(request.notifyUrl(), channel.notifyUrl()))
                    .build();
            JdPayApiConfigKit.setThreadLocalJdPayApiConfig(config);
            try {
                String response = JdPayApi.refund(toJson(model));
                return parseRefund(response, request);
            } finally {
                JdPayApiConfigKit.removeApiConfig(config);
            }
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "京东支付退款失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        }
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "京东支付退款查询单号不能为空");
        try {
            PaymentResult query = query(channel, request.refundNo());
            return new RefundResult(query.success(), request.refundNo(), query.tradeNo(),
                    query.message(), request.refundAmount(), query.status(), query.rawResponse());
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "京东支付退款查询失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        }
    }

    private JdPayApiConfig apiConfig(PaymentChannelConfig channel) {
        JdPayApiConfig config = new JdPayApiConfig();
        config.setAppId(requireText(channel.appId(), "京东支付应用ID不能为空"));
        config.setMchId(requireText(channel.merchantNo(), "京东支付商户号不能为空"));
        config.setRsaPrivateKey(requireText(channel.privateKey(), "京东支付RSA私钥不能为空"));
        config.setRsaPublicKey(requireText(channel.publicKey(), "京东支付RSA公钥不能为空"));
        config.setDesKey(requireText(channel.apiKey(), "京东支付DES密钥不能为空"));
        String domain = channel.ext("domain", null);
        if (domain != null && !domain.isBlank()) {
            config.setDomain(domain);
        }
        return config;
    }

    private PaymentResult parsePay(String response, PaymentRequest request, String subType) {
        boolean ok = response != null && response.contains("\"success\":true");
        String payUrl = extractJson(response, "payUrl");
        if (payUrl == null) {
            payUrl = extractJson(response, "qrCode");
        }
        return new PaymentResult(ok, extractJson(response, "tradeNum"),
                extractJson(response, "msg"), payUrl, subType, null, response, null,
                request.amount(), ok ? "PAYING" : "FAILED", response);
    }

    private PaymentResult parseQuery(String response, String orderNo) {
        String status = extractJson(response, "tradeState");
        if (status == null) {
            status = extractJson(response, "status");
        }
        boolean success = "SUCCESS".equals(status) || "TRADE_SUCCESS".equals(status);
        BigDecimal amount = null;
        String amountText = extractJson(response, "amount");
        if (amountText != null) {
            try {
                amount = new BigDecimal(amountText);
            } catch (NumberFormatException ignored) {
                amount = null;
            }
        }
        return new PaymentResult(success, extractJson(response, "tradeNum"),
                extractJson(response, "msg"), null, null, null, response, null,
                amount, success ? "SUCCESS" : status, response);
    }

    private RefundResult parseRefund(String response, RefundRequest request) {
        boolean ok = response != null && response.contains("\"success\":true");
        return new RefundResult(ok, request.refundNo(), extractJson(response, "tradeNum"),
                extractJson(response, "msg"), request.refundAmount(),
                ok ? "PROCESSING" : "FAILED", response);
    }

    private static boolean isSupportedSubType(String subType) {
        String upper = subType.trim().toUpperCase();
        return "WEB".equals(upper) || "H5".equals(upper) || "APP".equals(upper) || "JSAPI".equals(upper);
    }

    private static String tradeTypeOf(String subType) {
        String value = subType == null ? "" : subType.trim().toUpperCase();
        return switch (value) {
            case "H5" -> "H5";
            case "APP" -> "APP";
            default -> "PC";
        };
    }

    private static String toJson(Object model) {
        StringBuilder json = new StringBuilder("{");
        boolean first = true;
        try {
            for (java.lang.reflect.Method method : model.getClass().getMethods()) {
                if (!method.getName().startsWith("get") || method.getParameterCount() != 0
                        || method.getReturnType() == void.class) {
                    continue;
                }
                String name = decapitalize(method.getName().substring(3));
                Object value = method.invoke(model);
                if (value == null || String.valueOf(value).isBlank()) {
                    continue;
                }
                if (!first) {
                    json.append(',');
                }
                json.append('"').append(name).append("\":\"")
                        .append(escape(String.valueOf(value))).append('"');
                first = false;
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("京东支付请求组装失败: " + e.getMessage(), e);
        }
        return json.append('}').toString();
    }

    private static String decapitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private PaymentResult fail(String message) {
        return new PaymentResult(false, null, message, null, null, null, null, null, null, "FAILED", null);
    }

    private static String amountText(BigDecimal amount) {
        return amount == null ? "0.00" : amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private static String nowText() {
        return LocalDateTime.now().format(TRADE_TIME_FORMAT.withLocale(Locale.getDefault(Locale.Category.FORMAT)));
    }

    private static String truncate(String text, int max) {
        return text != null && text.length() > max ? text.substring(0, max) : text;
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
