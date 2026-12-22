package com.chua.payment.spi.result;

import java.math.BigDecimal;

/**
 * 渠道账户余额查询结果（SPI 契约）。
 *
 * <p>用于把「微信 / 支付宝等第三方渠道的商户资金账户余额」统一成同一个结果形状，
 * 与「站内钱包余额」（spring 业务模块的 {@code WalletAccount}）区分：本记录只承载
 * 渠道侧的只读查询结果，不做任何动账。</p>
 *
 * <p>三方语义：</p>
 * <ul>
 *   <li>{@code supported=false}：该渠道或该商户未开通余额查询能力（如未申请资金账户权限、
 *       IJPay 未封装对应接口），调用方应显示「该渠道暂不支持查询余额」。</li>
 *   <li>{@code supported=true} 且 {@code success=false}：能力具备但查询失败，
 *       {@code message} 给可读原因，{@code rawResponse} 保留渠道原始报文。</li>
 *   <li>{@code supported=true} 且 {@code success=true}：{@code available/frozen/total}
 *       至少有一个非空（渠道只回部分字段时允许缺省）。</li>
 * </ul>
 *
 * @param supported    该渠道是否具备余额查询能力（false 表示能力未开通，非查询失败）
 * @param success      查询是否成功（能力具备时的执行结果）
 * @param channelType  渠道类型（如 WECHAT / ALIPAY / UNIONPAY）
 * @param currency     币种（ISO 4217 代码，如 CNY / USD；渠道未回时为空）
 * @param available    可用余额（渠道口径，缺省为 null）
 * @param frozen       冻结金额（渠道口径，缺省为 null）
 * @param total        总余额（可用 + 冻结，渠道未直接回时可空）
 * @param message      可读结论或失败原因（不含密钥原文）
 * @param rawResponse  渠道原始响应（脱敏后的文本，可能为 null）
 * @author CH
 * @since 4.0.0.51
 */
public record ChannelBalance(
        boolean supported,
        boolean success,
        String channelType,
        String currency,
        BigDecimal available,
        BigDecimal frozen,
        BigDecimal total,
        String message,
        String rawResponse) {

    /**
     * 构造「该渠道不具备余额查询能力」的结果（能力未开通，非失败）。
     *
     * @param channelType 渠道类型
     * @param message     可读原因
     * @return 结果
     */
    public static ChannelBalance unsupported(String channelType, String message) {
        return new ChannelBalance(false, false, channelType, null, null, null, null, message, null);
    }

    /**
     * 构造「能力具备但查询失败」的结果。
     *
     * @param channelType 渠道类型
     * @param message     失败原因
     * @param rawResponse 渠道原始响应（可空）
     * @return 结果
     */
    public static ChannelBalance failed(String channelType, String message, String rawResponse) {
        return new ChannelBalance(true, false, channelType, null, null, null, null, message, rawResponse);
    }
}
