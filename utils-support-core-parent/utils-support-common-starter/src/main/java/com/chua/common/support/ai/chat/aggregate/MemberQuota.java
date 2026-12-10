package com.chua.common.support.ai.chat.aggregate;

import java.math.BigDecimal;

/**
 * 单个成员的配额限制（AND 条件）：并发、余额、token 累计额度。
 *
 * <p>三项互相 AND——任何一项达到边界该成员就不参与新请求；全都不配（或全为 0）
 * 表示该成员不限额。上限只由配置决定，运行时用量由 {@link MemberQuotaTracker} 维护。</p>
 *
 * <p>余额与 token 两类额度按「累计用量 ≥ 上限」判定用尽；余额由余额查询或人工录入提供，
 * 这条链路拿不到实时余额时只按累计调用成本折算（见 {@link #remainingBalance}）。</p>
 *
 * @param concurrency 并发上限（0 = 不限）
 * @param balanceLimit 余额上限（USD；0 = 不限），按累计成本消耗
 * @param tokenLimit token 累计上限（0 = 不限）
 * @param weight 权重（按权重策略使用，默认 1）
 * @param expireAt 额度到期时间（毫秒；null = 不参与「到期前用完」）
 * @author CH
 * @since 4.0.0.52
 */
public record MemberQuota(int concurrency, BigDecimal balanceLimit, long tokenLimit,
                          int weight, Long expireAt) {

    /** 不限额的默认值。 */
    public static final MemberQuota UNLIMITED = new MemberQuota(0, null, 0L, 1, null);

    /**
     * 紧凑构造：规整非法值（负数一律视为不限）。
     *
     * @param concurrency  并发上限
     * @param balanceLimit 余额上限
     * @param tokenLimit   token 上限
     * @param weight       权重
     * @param expireAt     到期时间
     */
    public MemberQuota {
        concurrency = Math.max(0, concurrency);
        tokenLimit = Math.max(0L, tokenLimit);
        weight = Math.max(1, weight);
        if (balanceLimit != null && balanceLimit.signum() <= 0) {
            balanceLimit = null;
        }
    }

    /**
     * 该成员是否配置了并发上限。
     *
     * @return true 表示有并发上限
     */
    public boolean limitsConcurrency() {
        return concurrency > 0;
    }

    /**
     * 该成员是否配置了余额上限。
     *
     * @return true 表示有余额上限
     */
    public boolean limitsBalance() {
        return balanceLimit != null;
    }

    /**
     * 该成员是否配置了 token 上限。
     *
     * @return true 表示有 token 上限
     */
    public boolean limitsTokens() {
        return tokenLimit > 0;
    }

    /**
     * 是否完全不限额（并发/余额/token 都未配置）。
     *
     * @return true 表示不限额
     */
    public boolean unlimited() {
        return !limitsConcurrency() && !limitsBalance() && !limitsTokens();
    }
}
