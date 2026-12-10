package com.chua.common.support.ai.chat.aggregate;

import java.math.BigDecimal;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 成员运行时用量：并发在途、累计 token、累计成本。
 *
 * <p>与 {@link MemberQuota}（上限，来自配置）分开：本类只记录事实，判定「还能不能用」
 * 由 {@link MemberUsage#exhausted} 结合上限算。进程内有效，重启清零（额度上限不退，
 * 因此重启只会「重新放行」，不会凭空超额）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class MemberUsageTracker {

    /** 成员标签 → 用量。 */
    private final ConcurrentMap<String, MemberUsage> usages = new ConcurrentHashMap<>();

    /**
     * 取（或建）成员用量。
     *
     * @param label 成员标签
     * @return 用量
     */
    public MemberUsage of(String label) {
        if (label == null) {
            return new MemberUsage();
        }
        return usages.computeIfAbsent(label, ignored -> new MemberUsage());
    }

    /**
     * 记录一次调用的用量。
     *
     * @param label 成员标签
     * @param tokens token 数（可为 0 / null）
     * @param cost   成本（USD；可为 null）
     */
    public void record(String label, Integer tokens, BigDecimal cost) {
        of(label).add(tokens == null ? 0L : Math.max(0, tokens),
                cost == null ? BigDecimal.ZERO : cost);
    }

    /**
     * 清空某个成员的累计（人工重置额度用）。
     *
     * @param label 成员标签
     */
    public void reset(String label) {
        of(label).reset();
    }

    /**
     * 单个成员的运行时用量（可变、线程安全）。
     */
    public static final class MemberUsage {

        /** 累计 token。 */
        private final AtomicLong tokens = new AtomicLong();
        /** 累计成本（微美元，避免 BigDecimal 竞争）。 */
        private final AtomicLong costMicros = new AtomicLong();
        /** 累计成功次数。 */
        private final AtomicLong calls = new AtomicLong();
        /** 累计失败次数。 */
        private final AtomicLong failures = new AtomicLong();
        /** 最近成功时间。 */
        private final AtomicLong lastSuccessAt = new AtomicLong();

        /**
         * 累加用量。
         *
         * @param tokenCount token 数
         * @param cost       成本
         */
        public void add(long tokenCount, BigDecimal cost) {
            tokens.addAndGet(tokenCount);
            if (cost != null && cost.signum() > 0) {
                costMicros.addAndGet(cost.multiply(BigDecimal.valueOf(1_000_000L)).longValue());
            }
            calls.incrementAndGet();
            lastSuccessAt.set(System.currentTimeMillis());
        }

        /**
         * 记一次失败。
         */
        public void fail() {
            failures.incrementAndGet();
        }

        /**
         * 清空累计（并发在途不计入）。
         */
        public void reset() {
            tokens.set(0L);
            costMicros.set(0L);
            calls.set(0L);
            failures.set(0L);
        }

        /**
         * 累计 token。
         *
         * @return token 数
         */
        public long tokens() {
            return tokens.get();
        }

        /**
         * 累计成本。
         *
         * @return 成本（USD）
         */
        public BigDecimal cost() {
            return BigDecimal.valueOf(costMicros.get()).movePointLeft(6);
        }

        /**
         * 累计成功次数。
         *
         * @return 次数
         */
        public long calls() {
            return calls.get();
        }

        /**
         * 累计失败次数。
         *
         * @return 次数
         */
        public long failures() {
            return failures.get();
        }

        /**
         * 最近成功时间。
         *
         * @return 毫秒；从未成功为 0
         */
        public long lastSuccessAt() {
            return lastSuccessAt.get();
        }

        /**
         * 按上限判定是否已用尽（余额与 token 两类）。
         *
         * @param quota 成员上限
         * @return true 表示已用尽，不应再派新请求
         */
        public boolean exhausted(MemberQuota quota) {
            if (quota == null) {
                return false;
            }
            if (quota.limitsTokens() && tokens.get() >= quota.tokenLimit()) {
                return true;
            }
            return quota.limitsBalance() && cost().compareTo(quota.balanceLimit()) >= 0;
        }

        /**
         * 余额剩余（未配置余额上限时返回 null）。
         *
         * @param quota 成员上限
         * @return 剩余金额；不限额时为 null
         */
        public BigDecimal remainingBalance(MemberQuota quota) {
            if (quota == null || !quota.limitsBalance()) {
                return null;
            }
            return quota.balanceLimit().subtract(cost());
        }
    }
}
