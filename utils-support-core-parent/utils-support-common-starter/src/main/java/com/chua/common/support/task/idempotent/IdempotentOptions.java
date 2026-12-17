package com.chua.common.support.task.idempotent;

import java.time.Duration;

/**
 * 幂等执行选项。
 *
 * <p><b>超时是事后判定</b>：{@code timeout} 只在动作返回后比较本次耗时，不会中断正在执行的动作。
 * 因此「超时」并不代表动作没有做完——副作用已经发生，是否采用返回结果、是否重试由调用方决定。</p>
 *
 * <p>{@code attempts} 是总尝试次数（含首次）。{@code >1} 时会在每次失败/超时后
 * 「释放抢占 → 退避 → 重新抢占 → 再执行」；重新抢占失败（被其它请求接手）时直接返回
 * {@link IdempotentResult.Status#DUPLICATE}，不会再执行。</p>
 *
 * @param timeout          单次执行的时间预算；null 表示不限制
 * @param attempts         总尝试次数，至少 1
 * @param retryBackoff     两次尝试之间的退避，null 视同不等待
 * @param releaseOnFailure 失败/超时是否释放抢占（true 才允许后续重试）
 * @param captureErrors    是否把 {@link Error} 也收进结果；false 时记录后重新抛出
 * @author CH
 * @since 4.0.0.51
 */
public record IdempotentOptions(Duration timeout,
                                int attempts,
                                Duration retryBackoff,
                                boolean releaseOnFailure,
                                boolean captureErrors) {

    /**
     * 紧凑构造器：规整非法输入，保证任意入参都能得到可执行的选项。
     */
    public IdempotentOptions {
        if (timeout != null && (timeout.isZero() || timeout.isNegative())) {
            timeout = null;
        }
        attempts = Math.max(1, attempts);
        if (retryBackoff == null || retryBackoff.isNegative()) {
            retryBackoff = Duration.ZERO;
        }
    }

    /** 默认选项：不限制耗时、只执行一次、失败释放抢占、Error 重新抛出。 */
    private static final IdempotentOptions DEFAULT =
            new IdempotentOptions(null, 1, Duration.ZERO, true, false);

    /**
     * 默认选项（不可变常量）。
     *
     * @return 默认选项
     */
    public static IdempotentOptions defaults() {
        return DEFAULT;
    }

    /**
     * 以本选项为基础改尝试次数。
     *
     * @param attempts 总尝试次数
     * @return 新选项
     */
    public IdempotentOptions withAttempts(int attempts) {
        return new IdempotentOptions(timeout, attempts, retryBackoff, releaseOnFailure, captureErrors);
    }

    /**
     * 以本选项为基础改时间预算。
     *
     * @param timeout 时间预算，null 表示不限制
     * @return 新选项
     */
    public IdempotentOptions withTimeout(Duration timeout) {
        return new IdempotentOptions(timeout, attempts, retryBackoff, releaseOnFailure, captureErrors);
    }

    /**
     * 是否配置了时间预算。
     *
     * @return 配置了返回 true
     */
    public boolean limited() {
        return timeout != null;
    }
}
