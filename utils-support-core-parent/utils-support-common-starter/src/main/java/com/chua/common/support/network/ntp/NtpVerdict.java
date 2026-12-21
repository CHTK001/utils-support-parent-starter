package com.chua.common.support.network.ntp;

/**
 * NTP 校准判定（客户端偏移阈值守卫的结论）。
 *
 * <p>客户端算出本机相对服务端的偏移后，按 {@link NtpConfig#getMaxOffsetMillis()}
 * 判定是否允许采用该校准：超出阈值即 {@link #OFFSET_EXCEEDED}（拒绝校准），
 * 阈值内或未配置阈值为 {@link #OK}。对齐 ntpd/chrony 与云端时间同步
 * 「时钟偏差过大就不做校准」的口径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum NtpVerdict {

    /**
     * 偏移在阈值内（或未配置阈值），允许将服务端时间用作校准
     */
    OK,

    /**
     * |offset| 超过配置的 maxOffsetMillis，拒绝校准
     */
    OFFSET_EXCEEDED
}
