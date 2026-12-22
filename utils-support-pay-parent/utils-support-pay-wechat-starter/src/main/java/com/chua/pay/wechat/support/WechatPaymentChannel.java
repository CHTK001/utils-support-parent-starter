package com.chua.pay.wechat.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.payment.spi.PaymentChannel;
import com.chua.payment.spi.PaymentChannelConfig;
import com.chua.payment.spi.request.PaymentRequest;
import com.chua.payment.spi.request.RefundRequest;
import com.chua.payment.spi.result.ChannelBalance;
import com.chua.payment.spi.result.PaymentResult;
import com.chua.payment.spi.result.RefundResult;
import com.ijpay.core.IJPayHttpResponse;
import com.ijpay.core.enums.RequestMethodEnum;
import com.ijpay.wxpay.WxPayApi;
import com.ijpay.wxpay.WxPayApiConfig;
import com.ijpay.wxpay.WxPayApiConfigKit;
import com.ijpay.wxpay.WxPayV3Api;
import com.ijpay.wxpay.WxPayV3ApiConfig;
import com.ijpay.wxpay.enums.v3.EcommerceApiEnum;
import com.ijpay.wxpay.model.v3.Amount;
import com.ijpay.wxpay.model.v3.Payer;
import com.ijpay.wxpay.model.v3.RefundAmount;
import com.ijpay.wxpay.model.v3.UnifiedOrderModel;

import java.math.BigDecimal;
import java.security.PrivateKey;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 微信支付 IJPay 实现：API v3 为主、API v2 兼容。
 *
 * <p>协议选择：通道配置 {@code extConfig.apiVersion} 为 {@code v2} 时走 v2，
 * 其余（含缺省）走 v3。子类型支持 NATIVE、JSAPI、MINI_PROGRAM、H5、APP、CODE。
 * v3 需要商户私钥（{@code privateKey} 为 PEM 文本或私钥文件路径）与
 * 商户证书序列号（{@code extConfig.merchantSerialNo}）；v2 需要商户 API 密钥
 * （{@code apiKey}）。金额按分传递。</p>
 */
@Spi({"wx", "wechat"})
public class WechatPaymentChannel implements PaymentChannel {

    private static final Set<String> SUB_TYPES = Set.of(
            "NATIVE", "JSAPI", "MINI_PROGRAM", "H5", "APP", "CODE");

    /** 过期时间格式（不可变且线程安全，类级复用避免逐次重解析） */
    private static final DateTimeFormatter EXPIRE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    @Override
    public boolean supports(String channelType, String channelSubType) {
        if (!"WECHAT".equalsIgnoreCase(channelType) && !"EPAY".equalsIgnoreCase(channelType)) {
            return false;
        }
        return channelSubType != null && SUB_TYPES.contains(channelSubType.toUpperCase());
    }

    @Override
    public PaymentResult pay(PaymentChannelConfig channel, PaymentRequest request) {
        if (isV2(channel)) {
            return payV2(channel, request);
        }
        return payV3(channel, request);
    }

    @Override
    public PaymentResult query(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "微信查单订单号不能为空");
        try {
            if (isV2(channel)) {
                requireText(channel.apiKey(), "微信APIv2商户API密钥不能为空");
                Map<String, String> params = baseV2Params(channel);
                params.put("out_trade_no", orderNo);
                String xml = WxPayApi.orderQuery(false, params);
                return parseV2Query(xml, orderNo);
            }
            IJPayHttpResponse response = v3Api(channel).queryByOutTradeNo(orderNo);
            return parseV3Query(response, orderNo);
        } catch (Exception e) {
            return fail("微信查单失败: " + e.getMessage());
        }
    }

    @Override
    public boolean close(PaymentChannelConfig channel, String orderNo) {
        require(orderNo, "微信关单订单号不能为空");
        try {
            if (isV2(channel)) {
                requireText(channel.apiKey(), "微信APIv2商户API密钥不能为空");
                Map<String, String> params = baseV2Params(channel);
                params.put("out_trade_no", orderNo);
                String xml = WxPayApi.closeOrder(params);
                return xml != null && xml.contains("<return_code><![CDATA[SUCCESS]]></return_code>");
            }
            IJPayHttpResponse response = v3Api(channel).closeOrder(orderNo);
            return response.getStatus() >= 200 && response.getStatus() < 300;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public RefundResult refund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "微信退款单号不能为空");
        try {
            if (isV2(channel)) {
                return refundV2(channel, request);
            }
            return refundV3(channel, request);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "微信退款失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        }
    }

    @Override
    public RefundResult queryRefund(PaymentChannelConfig channel, RefundRequest request) {
        require(request.refundNo(), "微信退款查询单号不能为空");
        try {
            if (isV2(channel)) {
                requireText(channel.apiKey(), "微信APIv2商户API密钥不能为空");
                Map<String, String> params = baseV2Params(channel);
                params.put("out_refund_no", request.refundNo());
                String xml = WxPayApi.orderRefundQuery(false, params);
                return parseV2RefundQuery(xml, request);
            }
            IJPayHttpResponse response = v3Api(channel).refundQueryByOutRefundNo(request.refundNo());
            return parseV3Refund(response, request);
        } catch (Exception e) {
            return new RefundResult(false, request.refundNo(), request.tradeNo(),
                    "微信退款查询失败: " + e.getMessage(), request.refundAmount(), "FAILED", null);
        }
    }

    @Override
    public ChannelBalance queryBalance(PaymentChannelConfig channel) {
        if (isV2(channel)) {
            return ChannelBalance.unsupported(channel.channelType(),
                    "微信 APIv2 未提供账户余额查询，需切换到 APIv3（商户私钥 + 证书序列号）");
        }
        String accountType = channel.ext("balanceAccountType", "BASIC");
        if (accountType == null || accountType.isBlank()) {
            accountType = "BASIC";
        }
        boolean hasPrivateKey = firstText(channel.privateKey(), channel.certPath(),
                channel.ext("keyPath", null)) != null;
        if (!hasPrivateKey) {
            return ChannelBalance.failed(channel.channelType(),
                    "微信余额查询需要 APIv3 商户私钥（privateKey 或 keyPath）与商户证书序列号", null);
        }
        try {
            // /v3/merchant/fund/balance/{account_type}：账户类型走路径参数，mchid 由 Authorization 承载
            IJPayHttpResponse response = v3Api(channel).executeWithQuery(
                    RequestMethodEnum.GET, EcommerceApiEnum.QUERY_MERCHANT_BALANCE,
                    Map.of(), accountType.trim().toUpperCase());
            String body = response == null ? null : response.getBody();
            int status = response == null ? 0 : response.getStatus();
            if (status < 200 || status >= 300) {
                return ChannelBalance.failed(channel.channelType(),
                        "微信余额查询失败: HTTP " + status + " " + firstText(extractJson(body, "message"), ""), body);
            }
            BigDecimal available = parseFen(extractJson(body, "available_amount"));
            BigDecimal pending = parseFen(extractJson(body, "pending_amount"));
            if (available == null && pending == null) {
                return ChannelBalance.failed(channel.channelType(), "微信余额查询未返回金额字段", body);
            }
            BigDecimal total = available == null ? null : available.add(pending == null ? BigDecimal.ZERO : pending);
            return new ChannelBalance(true, true, channel.channelType(), "CNY",
                    available, pending, total, "OK", body);
        } catch (Exception e) {
            return ChannelBalance.failed(channel.channelType(),
                    "微信余额查询失败: " + e.getMessage(), null);
        }
    }

    // ---------- v3 ----------

    private PaymentResult payV3(PaymentChannelConfig channel, PaymentRequest request) {
        try {
            UnifiedOrderModel model = new UnifiedOrderModel();
            model.setAppid(requireText(channel.appId(), "微信应用ID不能为空"));
            model.setMchid(requireText(channel.merchantNo(), "微信商户号不能为空"));
            model.setDescription(textOr(request.subject(), request.body(), "微信支付"));
            model.setOut_trade_no(require(request.orderNo(), "微信订单号不能为空"));
            model.setNotify_url(firstText(request.notifyUrl(), channel.notifyUrl()));
            model.setAttach(request.attach());
            model.setTime_expire(expireText(request.expireTime()));
            model.setAmount(new Amount().setTotal(toFen(request.amount())).setCurrency("CNY"));
            if (request.payerOpenId() != null && !request.payerOpenId().isBlank()) {
                model.setPayer(new Payer().setOpenid(request.payerOpenId()));
            }
            WxPayV3Api api = v3Api(channel);
            String subType = upper(channel.channelSubType());
            IJPayHttpResponse response = switch (subType) {
                case "JSAPI" -> api.jsapiPay(model);
                case "MINI_PROGRAM" -> api.miniProgramPay(model);
                case "APP" -> api.appPay(model);
                case "H5" -> api.h5Pay(model);
                case "CODE" -> api.codePay(model);
                default -> api.nativePay(model);
            };
            String body = response.getBody();
            String payUrl = extractJson(body, "code_url");
            if (payUrl == null) {
                payUrl = extractJson(body, "prepay_id");
            }
            return new PaymentResult(response.getStatus() >= 200 && response.getStatus() < 300,
                    extractJson(body, "transaction_id"), extractJson(body, "message"),
                    payUrl, subType, null, body, null, request.amount(), "PAYING", body);
        } catch (Exception e) {
            return fail("微信支付失败: " + e.getMessage());
        }
    }

    private RefundResult refundV3(PaymentChannelConfig channel, RefundRequest request) throws Exception {
        com.ijpay.wxpay.model.v3.RefundModel model = new com.ijpay.wxpay.model.v3.RefundModel();
        model.setOut_trade_no(request.orderNo());
        model.setOut_refund_no(request.refundNo());
        model.setTransaction_id(request.tradeNo());
        model.setReason(request.reason());
        model.setNotify_url(firstText(request.notifyUrl(), channel.notifyUrl()));
        model.setAmount(new RefundAmount()
                .setRefund(toFen(request.refundAmount()))
                .setTotal(toFen(request.totalAmount()))
                .setCurrency("CNY"));
        IJPayHttpResponse response = v3Api(channel).refund(model);
        return parseV3Refund(response, request);
    }

    private WxPayV3Api v3Api(PaymentChannelConfig channel) {
        WxPayV3ApiConfig config = new WxPayV3ApiConfig();
        config.setAppId(requireText(channel.appId(), "微信应用ID不能为空"));
        config.setMchId(requireText(channel.merchantNo(), "微信商户号不能为空"));
        config.setSerialNo(channel.ext("merchantSerialNo", null));
        config.setPlatSerialNo(channel.ext("platformSerialNo", null));
        config.setKeyPath(firstText(channel.certPath(), channel.ext("keyPath", null)));
        PrivateKey privateKey = parsePrivateKey(channel.privateKey());
        if (privateKey != null) {
            config.setPrivateKey(privateKey);
        }
        String domain = channel.ext("domain", null);
        if (domain != null && !domain.isBlank()) {
            config.setDomain(domain);
        }
        return new WxPayV3Api(config);
    }

    // ---------- v2 ----------

    private PaymentResult payV2(PaymentChannelConfig channel, PaymentRequest request) {
        try {
            requireText(channel.apiKey(), "微信APIv2商户API密钥不能为空");
            Map<String, String> params = baseV2Params(channel);
            params.put("body", textOr(request.subject(), request.body(), "微信支付"));
            params.put("out_trade_no", require(request.orderNo(), "微信订单号不能为空"));
            params.put("total_fee", String.valueOf(toFen(request.amount())));
            params.put("spbill_create_ip", firstText(request.clientIp(), "127.0.0.1"));
            String notifyUrl = firstText(request.notifyUrl(), channel.notifyUrl());
            if (notifyUrl != null && !notifyUrl.isBlank()) {
                params.put("notify_url", notifyUrl);
            }
            if (request.attach() != null && !request.attach().isBlank()) {
                params.put("attach", request.attach());
            }
            String subType = upper(channel.channelSubType());
            String tradeType = switch (subType) {
                case "JSAPI", "MINI_PROGRAM" -> "JSAPI";
                case "APP" -> "APP";
                case "H5" -> "MWEB";
                default -> "NATIVE";
            };
            params.put("trade_type", tradeType);
            if (request.payerOpenId() != null && !request.payerOpenId().isBlank()) {
                params.put("openid", request.payerOpenId());
            }
            WxPayApiConfig config = new WxPayApiConfig()
                    .setAppId(channel.appId())
                    .setMchId(channel.merchantNo())
                    .setApiKey(channel.apiKey())
                    .setPartnerKey(channel.apiKey());
            WxPayApiConfigKit.setThreadLocalWxPayApiConfig(config);
            try {
                String xml = WxPayApi.pushOrder(false, params);
                return parseV2Pay(xml, request, subType);
            } finally {
                WxPayApiConfigKit.removeApiConfig(config);
            }
        } catch (Exception e) {
            return fail("微信支付失败: " + e.getMessage());
        }
    }

    private RefundResult refundV2(PaymentChannelConfig channel, RefundRequest request) throws Exception {
        requireText(channel.apiKey(), "微信APIv2商户API密钥不能为空");
        Map<String, String> params = baseV2Params(channel);
        if (request.tradeNo() != null && !request.tradeNo().isBlank()) {
            params.put("transaction_id", request.tradeNo());
        }
        params.put("out_trade_no", request.orderNo());
        params.put("out_refund_no", request.refundNo());
        params.put("total_fee", String.valueOf(toFen(request.totalAmount())));
        params.put("refund_fee", String.valueOf(toFen(request.refundAmount())));
        if (request.notifyUrl() != null && !request.notifyUrl().isBlank()) {
            params.put("notify_url", request.notifyUrl());
        }
        WxPayApiConfig config = new WxPayApiConfig()
                .setAppId(channel.appId())
                .setMchId(channel.merchantNo())
                .setApiKey(channel.apiKey())
                .setPartnerKey(channel.apiKey());
        WxPayApiConfigKit.setThreadLocalWxPayApiConfig(config);
        try {
            String xml = WxPayApi.orderRefund(false, params, channel.certPath(), null);
            return parseV2Refund(xml, request);
        } finally {
            WxPayApiConfigKit.removeApiConfig(config);
        }
    }

    private Map<String, String> baseV2Params(PaymentChannelConfig channel) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appid", requireText(channel.appId(), "微信应用ID不能为空"));
        params.put("mch_id", requireText(channel.merchantNo(), "微信商户号不能为空"));
        params.put("nonce_str", java.util.UUID.randomUUID().toString().replace("-", ""));
        return params;
    }

    // ---------- 解析 ----------

    private PaymentResult parseV3Query(IJPayHttpResponse response, String orderNo) {
        String body = response.getBody();
        String tradeState = extractJson(body, "trade_state");
        boolean success = "SUCCESS".equals(tradeState);
        return new PaymentResult(success, extractJson(body, "transaction_id"),
                extractJson(body, "trade_state_desc"), null, null, null, body, null,
                parseAmount(body), success ? "SUCCESS" : tradeState, body);
    }

    private RefundResult parseV3Refund(IJPayHttpResponse response, RefundRequest request) {
        String body = response.getBody();
        String status = extractJson(body, "status");
        return new RefundResult(status != null, request.refundNo(),
                extractJson(body, "transaction_id"), extractJson(body, "reason"),
                request.refundAmount(), status, body);
    }

    private PaymentResult parseV2Pay(String xml, PaymentRequest request, String subType) {
        boolean ok = xml != null && xml.contains("<return_code><![CDATA[SUCCESS]]></return_code>");
        String codeUrl = extractXml(xml, "code_url");
        String prepayId = extractXml(xml, "prepay_id");
        String payUrl = codeUrl != null ? codeUrl : prepayId;
        return new PaymentResult(ok, extractXml(xml, "transaction_id"),
                extractXml(xml, "return_msg"), payUrl, subType, null, xml, null,
                request.amount(), ok ? "PAYING" : "FAILED", xml);
    }

    private PaymentResult parseV2Query(String xml, String orderNo) {
        String state = extractXml(xml, "trade_state");
        boolean success = "SUCCESS".equals(state);
        return new PaymentResult(success, extractXml(xml, "transaction_id"),
                extractXml(xml, "trade_state_desc"), null, null, null, xml, null,
                requestAmountFromXml(xml), success ? "SUCCESS" : state, xml);
    }

    private RefundResult parseV2Refund(String xml, RefundRequest request) {
        boolean ok = xml != null && xml.contains("<return_code><![CDATA[SUCCESS]]></return_code>");
        return new RefundResult(ok, request.refundNo(), extractXml(xml, "transaction_id"),
                extractXml(xml, "return_msg"), request.refundAmount(),
                ok ? "PROCESSING" : "FAILED", xml);
    }

    private RefundResult parseV2RefundQuery(String xml, RefundRequest request) {
        String status = extractXml(xml, "refund_status_0");
        return new RefundResult(status != null, request.refundNo(), extractXml(xml, "transaction_id"),
                extractXml(xml, "refund_status_0"), request.refundAmount(), status, xml);
    }

    // ---------- 工具 ----------

    private boolean isV2(PaymentChannelConfig channel) {
        return "v2".equalsIgnoreCase(channel.ext("apiVersion", "v3"));
    }

    private PaymentResult fail(String message) {
        return new PaymentResult(false, null, message, null, null, null, null, null, null, "FAILED", null);
    }

    private int toFen(BigDecimal amount) {
        if (amount == null) {
            return 0;
        }
        return amount.movePointRight(2).intValueExact();
    }

    private static String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase();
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

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String textOr(String... values) {
        String text = firstText(values);
        return text == null ? "" : text;
    }

    private static String expireText(LocalDateTime expireTime) {
        if (expireTime == null) {
            return null;
        }
        return expireTime.format(EXPIRE_FORMAT.withLocale(java.util.Locale.getDefault(java.util.Locale.Category.FORMAT)));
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

    private static String extractXml(String xml, String key) {
        if (xml == null) {
            return null;
        }
        String open = "<" + key + ">";
        String cdataOpen = "<![CDATA[";
        int index = xml.indexOf(open);
        if (index < 0) {
            return null;
        }
        int start = index + open.length();
        if (xml.startsWith(cdataOpen, start)) {
            start += cdataOpen.length();
            int end = xml.indexOf("]]>", start);
            return end < 0 ? null : xml.substring(start, end);
        }
        int end = xml.indexOf("</" + key + ">", start);
        return end < 0 ? null : xml.substring(start, end);
    }

    private static BigDecimal parseAmount(String body) {
        String total = extractJson(body, "total");
        if (total == null) {
            total = extractJson(body, "amount");
        }
        if (total == null) {
            return null;
        }
        try {
            return new BigDecimal(total).movePointLeft(2);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 解析微信 APIv3 的「分」金额字段（余额类接口直接回整数分，不经 {@code amount.total} 嵌套）。
     *
     * @param value 分金额文本
     * @return 元金额，缺失或非法时为 null
     */
    private static BigDecimal parseFen(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value.trim()).movePointLeft(2);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal requestAmountFromXml(String xml) {
        String total = extractXml(xml, "total_fee");
        if (total == null) {
            return null;
        }
        try {
            return new BigDecimal(total).movePointLeft(2);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static PrivateKey parsePrivateKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        if (!text.contains("PRIVATE KEY")) {
            return null;
        }
        try {
            String base64 = text.replaceAll("-----[^-]+-----", "").replaceAll("\\s", "");
            byte[] decoded = java.util.Base64.getDecoder().decode(base64);
            return java.security.KeyFactory.getInstance("RSA")
                    .generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(decoded));
        } catch (Exception e) {
            throw new IllegalArgumentException("微信商户私钥解析失败: " + e.getMessage(), e);
        }
    }
}
