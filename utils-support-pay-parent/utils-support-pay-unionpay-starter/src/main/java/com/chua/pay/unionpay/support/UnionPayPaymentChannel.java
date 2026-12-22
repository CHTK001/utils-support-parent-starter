package com.chua.pay.unionpay.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;
import com.ijpay.unionpay.UnionPayApi;
import com.ijpay.unionpay.UnionPayApiConfig;
import com.ijpay.unionpay.UnionPayApiConfigKit;
import com.ijpay.unionpay.enums.ServiceEnum;
import com.ijpay.unionpay.model.OrderQueryModel;
import com.ijpay.unionpay.model.RefundModel;
import com.ijpay.unionpay.model.UnifiedOrderModel;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 银联支付 IJPay 实现：统一下单、查单、关单与退款。
 *
 * <p>子类型口径：NATIVE（扫码）、JSAPI（银联 JS 支付）、APP（微信 APP 通道由银联侧区分）、
 * MINI_PROGRAM、H5、WEB、WAP。金额按分传递，服务名取 IJPay {@link ServiceEnum} 的服务代码，
 * 网关地址取通道配置 {@code serverUrl}（缺省 IJPay 默认网关）。</p>
 */
@Spi({"unionpay", "union"})
public class UnionPayPaymentChannel implements PaymentChannel {

    /** 银联交易时间格式（不可变且线程安全，类级复用避免每次请求重解析） */
    private static final DateTimeFormatter TRADE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @Override
    public boolean supports(String channelType, String channelSubType) {
        return "UNIONPAY".equalsIgnoreCase(channelType)
                && (channelSubType == null || isSupportedSubType(channelSubType));
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        UnionPayApiConfig config = apiConfig(channel);
        UnionPayApiConfigKit.setThreadLocalApiConfig(config);
        try {
            ServiceEnum service = serviceOfEnum(channel.channelSubType());
            UnifiedOrderModel model = UnifiedOrderModel.builder()
                    .service(serviceCode(service))
                    .version("2.0")
                    .charset("UTF-8")
                    .sign_type("MD5")
                    .mch_id(requireText(channel.merchantNo(), "银联商户号不能为空"))
                    .appid(channel.appId())
                    .out_trade_no(require(request.orderNo(), "银联订单号不能为空"))
                    .body(firstText(request.subject(), request.body()))
                    .total_fee(String.valueOf(toFen(request.amount())))
                    .customer_ip(firstText(request.clientIp(), "127.0.0.1"))
                    .notify_url(firstText(request.notifyUrl(), channel.notifyUrl()))
                    .time_start(nowText())
                    .time_expire(expireText(request.expireTime()))
                    .nonce_str(nonce())
                    .build();
            String xml = UnionPayApi.execution(gatewayUrl(channel), toParams(model));
            return parsePay(xml, request, channel.channelSubType());
        } catch (Exception e) {
            return fail("银联支付失败: " + e.getMessage());
        } finally {
            UnionPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "银联查单订单号不能为空");
        UnionPayApiConfig config = apiConfig(channel);
        UnionPayApiConfigKit.setThreadLocalApiConfig(config);
        try {
            OrderQueryModel model = OrderQueryModel.builder()
                    .service(serviceCode(ServiceEnum.QUERY))
                    .version("2.0")
                    .charset("UTF-8")
                    .sign_type("MD5")
                    .mch_id(requireText(channel.merchantNo(), "银联商户号不能为空"))
                    .out_trade_no(orderNo)
                    .nonce_str(nonce())
                    .build();
            String xml = UnionPayApi.execution(gatewayUrl(channel), toParams(model));
            return parseQuery(xml, orderNo);
        } catch (Exception e) {
            return fail("银联查单失败: " + e.getMessage());
        } finally {
            UnionPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public boolean close(PaymentChannelConfig channel, String orderNo) {
        UnionPayApiConfig config = apiConfig(channel);
        UnionPayApiConfigKit.setThreadLocalApiConfig(config);
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("service", serviceCode(ServiceEnum.CLOSE));
            params.put("version", "2.0");
            params.put("charset", "UTF-8");
            params.put("sign_type", "MD5");
            params.put("mch_id", requireText(channel.merchantNo(), "银联商户号不能为空"));
            params.put("out_trade_no", orderNo);
            params.put("nonce_str", nonce());
            String xml = UnionPayApi.execution(gatewayUrl(channel), params);
            return xml != null && xml.contains("SUCCESS");
        } catch (Exception e) {
            return false;
        } finally {
            UnionPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "银联退款单号不能为空");
        UnionPayApiConfig config = apiConfig(channel);
        UnionPayApiConfigKit.setThreadLocalApiConfig(config);
        try {
            RefundModel model = RefundModel.builder()
                    .service(serviceCode(ServiceEnum.REFUND))
                    .version("2.0")
                    .charset("UTF-8")
                    .sign_type("MD5")
                    .mch_id(requireText(channel.merchantNo(), "银联商户号不能为空"))
                    .out_trade_no(request.orderNo())
                    .transaction_id(request.tradeNo())
                    .out_refund_no(request.refundNo())
                    .total_fee(String.valueOf(toFen(request.totalAmount())))
                    .refund_fee(String.valueOf(toFen(request.refundAmount())))
                    .op_user_id("admin")
                    .nonce_str(nonce())
                    .build();
            String xml = UnionPayApi.execution(gatewayUrl(channel), toParams(model));
            return parseRefund(xml, request);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "银联退款失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        } finally {
            UnionPayApiConfigKit.removeApiConfig(config);
        }
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "银联退款查询单号不能为空");
        UnionPayApiConfig config = apiConfig(channel);
        UnionPayApiConfigKit.setThreadLocalApiConfig(config);
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("service", serviceCode(ServiceEnum.REFUND_QUERY));
            params.put("version", "2.0");
            params.put("charset", "UTF-8");
            params.put("sign_type", "MD5");
            params.put("mch_id", requireText(channel.merchantNo(), "银联商户号不能为空"));
            params.put("out_refund_no", request.refundNo());
            params.put("nonce_str", nonce());
            String xml = UnionPayApi.execution(gatewayUrl(channel), params);
            return parseRefundQuery(xml, request);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "银联退款查询失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        } finally {
            UnionPayApiConfigKit.removeApiConfig(config);
        }
    }

    private UnionPayApiConfig apiConfig(PaymentChannelConfig channel) {
        UnionPayApiConfig config = new UnionPayApiConfig();
        config.setMchId(requireText(channel.merchantNo(), "银联商户号不能为空"));
        config.setApiKey(requireText(channel.apiKey(), "银联商户API密钥不能为空"));
        String serverUrl = channel.ext("serverUrl", null);
        if (serverUrl != null && !serverUrl.isBlank()) {
            config.setServerUrl(serverUrl);
        }
        return config;
    }

    private static String gatewayUrl(PaymentChannelConfig channel) {
        String serverUrl = channel.ext("serverUrl", null);
        return serverUrl != null && !serverUrl.isBlank() ? serverUrl : "https://gateway.95516.com/gateway/api/payTrans.do";
    }

    private PaymentResult parsePay(String xml, PaymentRequest request, String subType) {
        boolean ok = xml != null && xml.contains("SUCCESS");
        String payUrl = extractXml(xml, "code_url");
        if (payUrl == null) {
            payUrl = extractXml(xml, "pay_url");
        }
        if (payUrl == null) {
            payUrl = extractXml(xml, "qr_code");
        }
        return new PaymentResult(ok, extractXml(xml, "transaction_id"),
                extractXml(xml, "return_msg"), payUrl, subType, null, xml, null,
                request.amount(), ok ? "PAYING" : "FAILED", xml);
    }

    private PaymentResult parseQuery(String xml, String orderNo) {
        String state = extractXml(xml, "trade_state");
        if (state == null) {
            state = extractXml(xml, "result_code");
        }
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
        boolean ok = xml != null && xml.contains("SUCCESS");
        return new RefundResult(ok, request.refundNo(), extractXml(xml, "transaction_id"),
                extractXml(xml, "return_msg"), request.refundAmount(),
                ok ? "PROCESSING" : "FAILED", xml);
    }

    private RefundResult parseRefundQuery(String xml, RefundRequest request) {
        String status = extractXml(xml, "refund_status");
        if (status == null) {
            status = extractXml(xml, "result_code");
        }
        return new RefundResult(status != null, request.refundNo(), extractXml(xml, "transaction_id"),
                status, request.refundAmount(), status, xml);
    }

    private static boolean isSupportedSubType(String subType) {
        String upper = subType.trim().toUpperCase();
        return "NATIVE".equals(upper) || "JSAPI".equals(upper) || "APP".equals(upper)
                || "MINI_PROGRAM".equals(upper) || "H5".equals(upper) || "WEB".equals(upper) || "WAP".equals(upper);
    }

    private static ServiceEnum serviceOfEnum(String subType) {
        String value = subType == null ? "" : subType.trim().toUpperCase();
        return switch (value) {
            case "APP" -> ServiceEnum.WEI_XIN_APP_PAY;
            case "NATIVE" -> ServiceEnum.NATIVE;
            case "JSAPI", "MINI_PROGRAM" -> ServiceEnum.WEI_XIN_JS_PAY;
            case "H5", "WEB", "WAP" -> ServiceEnum.UNION_JS_PAY;
            default -> ServiceEnum.WEI_XIN_JS_PAY;
        };
    }

    private static String serviceCode(ServiceEnum service) {
        // IJPay 3.0.0 的 ServiceEnum 构造参数即网关 service 代码（常量池 unified.trade.* / pay.*），
        // 枚举本身只暴露 toString=name()，因此在这里按枚举名映射真实服务代码，禁止拿枚举名当网关值。
        return switch (service) {
            case MICRO_PAY -> "unified.trade.micropay";
            case NATIVE -> "unified.trade.native";
            case WEI_XIN_JS_PAY -> "pay.weixin.jspay";
            case WEI_XIN_APP_PAY -> "pay.weixin.raw.app";
            case QUERY -> "unified.trade.query";
            case REFUND -> "unified.trade.refund";
            case REFUND_QUERY -> "unified.trade.refundquery";
            case CLOSE -> "unified.trade.close";
            case MICRO_PAY_REVERSE -> "unified.micropay.reverse";
            case AUTH_CODE_TO_OPENID -> "unified.tools.authcodetoopenid";
            case UNION_PAY_USER_ID -> "pay.unionpay.userid";
            case UNION_JS_PAY -> "pay.unionpay.jspay";
            case ALI_PAY_JS_PAY -> "pay.alipay.jspay";
            case BILL_MERCHANT -> "pay.bill.merchant";
            case BILL_BIG_MERCHANT -> "pay.bill.bigMerchant";
            case BILL_AGENT -> "pay.bill.agent";
        };
    }

    private static Map<String, String> toParams(Object model) {
        Map<String, String> params = new LinkedHashMap<>();
        try {
            for (java.lang.reflect.Method method : model.getClass().getMethods()) {
                if (!method.getName().startsWith("get") || method.getParameterCount() != 0
                        || method.getReturnType() == void.class) {
                    continue;
                }
                String name = decapitalize(method.getName().substring(3));
                Object value = method.invoke(model);
                if (value != null && !String.valueOf(value).isBlank()) {
                    params.put(name, String.valueOf(value));
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("银联请求组装失败: " + e.getMessage(), e);
        }
        return params;
    }

    private static String decapitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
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
        return expireTime == null ? null
                : expireTime.format(TRADE_TIME_FORMAT.withLocale(Locale.getDefault(Locale.Category.FORMAT)));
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
