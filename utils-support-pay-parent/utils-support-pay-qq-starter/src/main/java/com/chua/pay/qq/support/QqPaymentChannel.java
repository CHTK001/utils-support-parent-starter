package com.chua.pay.qq.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;
import com.ijpay.qqpay.QqPayApi;
import com.ijpay.qqpay.QqPayApiConfig;
import com.ijpay.qqpay.QqPayApiConfigKit;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * QQ 钱包支付 IJPay 实现：统一下单、查单、关单、退款与退款查询。
 *
 * <p>真实坐标为 {@code IJPay-QQ}（{@code IJPay-QQPay} 不存在）。金额按分传递，
 * 商户号走 {@code merchantNo}，应用 ID 走 {@code appId}，支付密钥走 {@code apiKey}。</p>
 */
@Spi({"qq", "qqpay"})
public class QqPaymentChannel implements PaymentChannel {

    private static final Set<String> SUB_TYPES = Set.of("NATIVE", "JSAPI", "APP", "H5", "MINI_PROGRAM");

    /** QQ 支付时间格式（不可变且线程安全，类级复用避免每次请求重解析） */
    private static final DateTimeFormatter TRADE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @Override
    public boolean supports(String channelType, String channelSubType) {
        return "QQ".equalsIgnoreCase(channelType)
                && (channelSubType == null || SUB_TYPES.contains(channelSubType.toUpperCase()));
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        QqPayApiConfig config = apiConfig(channel);
        QqPayApiConfigKit.setThreadLocalQqPayApiConfig(config);
        try {
            Map<String, String> params = baseParams(channel);
            params.put("body", firstText(request.subject(), request.body(), "QQ钱包支付"));
            params.put("out_trade_no", require(request.orderNo(), "QQ钱包订单号不能为空"));
            params.put("total_fee", String.valueOf(toFen(request.amount())));
            params.put("spbill_create_ip", firstText(request.clientIp(), "127.0.0.1"));
            String notifyUrl = firstText(request.notifyUrl(), channel.notifyUrl());
            if (notifyUrl != null) {
                params.put("notify_url", notifyUrl);
            }
            if (request.attach() != null && !request.attach().isBlank()) {
                params.put("attach", request.attach());
            }
            String subType = channel.channelSubType() == null ? "NATIVE" : channel.channelSubType().toUpperCase();
            params.put("trade_type", tradeTypeOf(subType));
            params.put("time_start", nowText());
            if (request.expireTime() != null) {
                params.put("time_expire", expireText(request.expireTime()));
            }
            String xml = QqPayApi.unifiedOrder(params);
            return parsePay(xml, request, subType);
        } catch (Exception e) {
            return fail("QQ钱包支付失败: " + e.getMessage());
        } finally {
            QqPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "QQ钱包查单订单号不能为空");
        QqPayApiConfig config = apiConfig(channel);
        QqPayApiConfigKit.setThreadLocalQqPayApiConfig(config);
        try {
            Map<String, String> params = baseParams(channel);
            params.put("out_trade_no", orderNo);
            String xml = QqPayApi.orderQuery(params);
            return parseQuery(xml, orderNo);
        } catch (Exception e) {
            return fail("QQ钱包查单失败: " + e.getMessage());
        } finally {
            QqPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public boolean close(PaymentChannelConfig channel, String orderNo) {
        QqPayApiConfig config = apiConfig(channel);
        QqPayApiConfigKit.setThreadLocalQqPayApiConfig(config);
        try {
            Map<String, String> params = baseParams(channel);
            params.put("out_trade_no", orderNo);
            String xml = QqPayApi.closeOrder(params);
            return xml != null && xml.contains("<return_code><![CDATA[SUCCESS]]></return_code>");
        } catch (Exception e) {
            return false;
        } finally {
            QqPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "QQ钱包退款单号不能为空");
        QqPayApiConfig config = apiConfig(channel);
        QqPayApiConfigKit.setThreadLocalQqPayApiConfig(config);
        try {
            Map<String, String> params = baseParams(channel);
            if (request.tradeNo() != null && !request.tradeNo().isBlank()) {
                params.put("transaction_id", request.tradeNo());
            }
            params.put("out_trade_no", request.orderNo());
            params.put("out_refund_no", request.refundNo());
            params.put("total_fee", String.valueOf(toFen(request.totalAmount())));
            params.put("refund_fee", String.valueOf(toFen(request.refundAmount())));
            params.put("op_user_id", "admin");
            String notifyUrl = firstText(request.notifyUrl(), channel.notifyUrl());
            if (notifyUrl != null) {
                params.put("notify_url", notifyUrl);
            }
            String xml = QqPayApi.orderRefund(params, channel.certPath(), null);
            return parseRefund(xml, request);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "QQ钱包退款失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        } finally {
            QqPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "QQ钱包退款查询单号不能为空");
        QqPayApiConfig config = apiConfig(channel);
        QqPayApiConfigKit.setThreadLocalQqPayApiConfig(config);
        try {
            Map<String, String> params = baseParams(channel);
            params.put("out_refund_no", request.refundNo());
            String xml = QqPayApi.refundQuery(params);
            return parseRefundQuery(xml, request);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "QQ钱包退款查询失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        } finally {
            QqPayApiConfigKit.removeApiConfig(config);
        }
    }

    private QqPayApiConfig apiConfig(PaymentChannelConfig channel) {
        QqPayApiConfig config = new QqPayApiConfig();
        config.setAppId(requireText(channel.appId(), "QQ钱包应用ID不能为空"));
        config.setMchId(requireText(channel.merchantNo(), "QQ钱包商户号不能为空"));
        config.setPartnerKey(requireText(channel.apiKey(), "QQ钱包支付密钥不能为空"));
        String domain = channel.ext("domain", null);
        if (domain != null && !domain.isBlank()) {
            config.setDomain(domain);
        }
        return config;
    }

    private Map<String, String> baseParams(PaymentChannelConfig channel) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appid", requireText(channel.appId(), "QQ钱包应用ID不能为空"));
        params.put("mch_id", requireText(channel.merchantNo(), "QQ钱包商户号不能为空"));
        params.put("nonce_str", nonce());
        params.put("sign_type", "MD5");
        return params;
    }

    private PaymentResult parsePay(String xml, PaymentRequest request, String subType) {
        boolean ok = xml != null && xml.contains("<return_code><![CDATA[SUCCESS]]></return_code>");
        String payUrl = extractXml(xml, "code_url");
        if (payUrl == null) {
            payUrl = extractXml(xml, "pay_url");
        }
        return new PaymentResult(ok, extractXml(xml, "transaction_id"),
                extractXml(xml, "return_msg"), payUrl, subType, null, xml, null,
                request.amount(), ok ? "PAYING" : "FAILED", xml);
    }

    private PaymentResult parseQuery(String xml, String orderNo) {
        String state = extractXml(xml, "trade_state");
        boolean success = "SUCCESS".equals(state);
        BigDecimal amount = null;
        String total = extractXml(xml, "total_fee");
        if (total != null) {
            try {
                amount = new BigDecimal(total).movePointLeft(2);
            } catch (NumberFormatException ignored) {
                amount = null;
            }
        }
        return new PaymentResult(success, extractXml(xml, "transaction_id"),
                extractXml(xml, "trade_state_desc"), null, null, null, xml, null,
                amount, success ? "SUCCESS" : state, xml);
    }

    private RefundResult parseRefund(String xml, RefundRequest request) {
        boolean ok = xml != null && xml.contains("<return_code><![CDATA[SUCCESS]]></return_code>");
        return new RefundResult(ok, request.refundNo(), extractXml(xml, "transaction_id"),
                extractXml(xml, "return_msg"), request.refundAmount(),
                ok ? "PROCESSING" : "FAILED", xml);
    }

    private RefundResult parseRefundQuery(String xml, RefundRequest request) {
        String status = extractXml(xml, "refund_status_0");
        if (status == null) {
            status = extractXml(xml, "refund_status");
        }
        return new RefundResult(status != null, request.refundNo(), extractXml(xml, "transaction_id"),
                status, request.refundAmount(), status, xml);
    }

    private static String tradeTypeOf(String subType) {
        return switch (subType) {
            case "JSAPI", "MINI_PROGRAM" -> "JSAPI";
            case "APP" -> "APP";
            case "H5" -> "MWEB";
            default -> "NATIVE";
        };
    }

    private PaymentResult fail(String message) {
        return new PaymentResult(false, null, message, null, null, null, null, null, null, "FAILED", null);
    }

    private static String nonce() {
        return java.util.UUID.randomUUID().toString().replace("-", "");
    }

    private static int toFen(BigDecimal amount) {
        return amount == null ? 0 : amount.movePointRight(2).intValueExact();
    }

    private static String nowText() {
        return LocalDateTime.now().format(TRADE_TIME_FORMAT.withLocale(Locale.getDefault(Locale.Category.FORMAT)));
    }

    private static String expireText(LocalDateTime expireTime) {
        return expireTime.format(TRADE_TIME_FORMAT.withLocale(Locale.getDefault(Locale.Category.FORMAT)));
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

    private static String extractXml(String xml, String key) {
        if (xml == null) {
            return null;
        }
        String open = "<" + key + ">";
        int index = xml.indexOf(open);
        if (index < 0) {
            return null;
        }
        int start = index + open.length();
        if (xml.startsWith("<![CDATA[", start)) {
            start += "<![CDATA[".length();
            int end = xml.indexOf("]]>", start);
            return end < 0 ? null : xml.substring(start, end);
        }
        int end = xml.indexOf("</" + key + ">", start);
        return end < 0 ? null : xml.substring(start, end);
    }
}
