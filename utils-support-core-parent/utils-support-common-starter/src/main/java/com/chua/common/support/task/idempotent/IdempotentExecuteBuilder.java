package com.chua.common.support.task.idempotent;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * 幂等执行的链式构建器。
 *
 * <pre>{@code
 * IdempotentResult<Order> result = IdempotentFlow.of("order:pay")
 *         .executeBuilder(() -> pay(orderNo))
 *         .key(orderNo)
 *         .timeout(Duration.ofSeconds(3))
 *         .attempts(3)
 *         .retry(Duration.ofMillis(200))
 *         .execute();
 * }</pre>
 *
 * <p>链式状态只属于本次构建，不写回 {@link IdempotentFlow} 单例，
 * 因此并发场景下不同请求的选项互不影响。</p>
 *
 * @param <T> 动作返回值类型
 * @author CH
 * @since 4.0.0.51
 */
public final class IdempotentExecuteBuilder<T> {

    /** 所属幂等流 */
    private final IdempotentFlow flow;

    /** 待执行动作 */
    private final Supplier<T> action;

    /** 幂等键 */
    private String key;

    /** 单次执行时间预算 */
    private Duration timeout;

    /** 总尝试次数 */
    private int attempts = 1;

    /** 重试退避 */
    private Duration retryBackoff = Duration.ZERO;

    /** 失败/超时是否释放抢占 */
    private boolean releaseOnFailure = true;

    /** 是否把 Error 也收进结果 */
    private boolean captureErrors;

    IdempotentExecuteBuilder(IdempotentFlow flow, Supplier<T> action) {
        this.flow = flow;
        this.action = action;
    }

    /**
     * 设置业务幂等键（必填）。
     *
     * @param key 业务幂等键
     * @return this
     */
    public IdempotentExecuteBuilder<T> key(String key) {
        this.key = key;
        return this;
    }

    /**
     * 设置单次执行的时间预算；null 表示不限制。
     *
     * @param timeout 时间预算
     * @return this
     */
    public IdempotentExecuteBuilder<T> timeout(Duration timeout) {
        this.timeout = timeout;
        return this;
    }

    /**
     * 以毫秒设置单次执行的时间预算；{@code <=0} 表示不限制。
     *
     * @param millis 毫秒
     * @return this
     */
    public IdempotentExecuteBuilder<T> timeoutMillis(long millis) {
        this.timeout = millis <= 0 ? null : Duration.ofMillis(millis);
        return this;
    }

    /**
     * 设置总尝试次数（含首次）。
     *
     * @param attempts 尝试次数，至少 1
     * @return this
     */
    public IdempotentExecuteBuilder<T> attempts(int attempts) {
        this.attempts = Math.max(1, attempts);
        return this;
    }

    /**
     * 设置两次尝试之间的退避。
     *
     * @param backoff 退避时长；null/负数视同不等待
     * @return this
     */
    public IdempotentExecuteBuilder<T> retry(Duration backoff) {
        this.retryBackoff = backoff == null || backoff.isNegative() ? Duration.ZERO : backoff;
        return this;
    }

    /**
     * 以毫秒设置重试退避。
     *
     * @param millis 毫秒
     * @return this
     */
    public IdempotentExecuteBuilder<T> retryMillis(long millis) {
        this.retryBackoff = millis <= 0 ? Duration.ZERO : Duration.ofMillis(millis);
        return this;
    }

    /**
     * 一次性设置尝试次数与退避。
     *
     * @param attempts 尝试次数，至少 1
     * @param backoff  退避时长
     * @return this
     */
    public IdempotentExecuteBuilder<T> retry(int attempts, Duration backoff) {
        return attempts(attempts).retry(backoff);
    }

    /**
     * 失败/超时是否释放抢占；false 时抢占保持，后续请求会被判为处理中。
     *
     * @param value 是否释放
     * @return this
     */
    public IdempotentExecuteBuilder<T> releaseOnFailure(boolean value) {
        this.releaseOnFailure = value;
        return this;
    }

    /**
     * 是否把 {@link Error} 也收进结果；false 时记录后重新抛出。
     *
     * @param value 是否捕获
     * @return this
     */
    public IdempotentExecuteBuilder<T> captureErrors(boolean value) {
        this.captureErrors = value;
        return this;
    }

    /**
     * 当前构建出的选项（只读快照）。
     *
     * @return 选项
     */
    public IdempotentOptions options() {
        return new IdempotentOptions(timeout, attempts, retryBackoff, releaseOnFailure, captureErrors);
    }

    /**
     * 按当前链式配置执行。
     *
     * @return 执行结果
     */
    public IdempotentResult<T> execute() {
        return flow.executeResult(key, options(), action);
    }

    /**
     * 按当前链式配置异步执行（与 {@link #execute()} 同语义，不占用调用线程）。
     *
     * @return 异步任务句柄
     */
    public IdempotentTask<T> executeAsync() {
        return flow.executeAsync(key, options(), IdempotentAction.of(action));
    }
}
