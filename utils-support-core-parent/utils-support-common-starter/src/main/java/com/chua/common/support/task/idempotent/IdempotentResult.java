package com.chua.common.support.task.idempotent;

import java.time.Duration;
import java.util.Objects;

/**
 * 一次幂等执行的结果。
 *
 * <p>与「抛异常」的旧入口不同，本结果把成功、重复、失败与超时统一成一个返回值，
 * 异常与 {@link Error} 都收在 {@link #error()} 里（是否捕获 Error 由
 * {@link IdempotentOptions#captureErrors()} 决定）。</p>
 *
 * @param status   执行状态
 * @param value    动作返回值；失败时可能为 null，超时时可能是「已完成但超出预算」的结果
 * @param error    失败或超时的原因，成功时为 null
 * @param message  可读说明
 * @param elapsed  从抢占开始到本次返回的总耗时
 * @param attempts 实际执行的尝试次数
 * @param <T>      返回值类型
 * @author CH
 * @since 4.0.0.51
 */
public record IdempotentResult<T>(Status status,
                                  T value,
                                  Throwable error,
                                  String message,
                                  Duration elapsed,
                                  int attempts) {

    /**
     * 执行状态。
     */
    public enum Status {
        /** 动作执行完成并已标记为已完成 */
        SUCCEEDED,
        /** 幂等键已被占用（处理中或已完成），本次未执行动作 */
        DUPLICATE,
        /** 动作抛出异常且尝试次数用尽（或不可重试） */
        FAILED,
        /** 动作已完成但耗时超出预算（事后判定） */
        TIMEOUT,
        /** 动作已完成，但抢占已过期被其它请求接手，本次结果未标记完成 */
        SUPERSEDED
    }

    /**
     * 紧凑构造器：补齐空说明与负耗时。
     */
    public IdempotentResult {
        Objects.requireNonNull(status, "status");
        message = message == null ? "" : message;
        elapsed = elapsed == null ? Duration.ZERO : elapsed;
        attempts = Math.max(attempts, 0);
    }

    static <T> IdempotentResult<T> succeeded(T value, int attempts, Duration elapsed) {
        return new IdempotentResult<>(Status.SUCCEEDED, value, null, "处理成功", elapsed, attempts);
    }

    static <T> IdempotentResult<T> duplicate(Duration elapsed) {
        return new IdempotentResult<>(Status.DUPLICATE, null, null,
                "幂等键已被占用（处理中或已完成），本次未执行", elapsed, 0);
    }

    static <T> IdempotentResult<T> failed(Throwable error, int attempts, Duration elapsed) {
        return new IdempotentResult<>(Status.FAILED, null, error,
                "执行失败: " + describe(error), elapsed, attempts);
    }

    static <T> IdempotentResult<T> timedOut(T value, Throwable error, int attempts, Duration elapsed) {
        return new IdempotentResult<>(Status.TIMEOUT, value, error,
                "执行耗时超出预算: " + describe(error), elapsed, attempts);
    }

    static <T> IdempotentResult<T> interrupted(Throwable error, int attempts, Duration elapsed) {
        return new IdempotentResult<>(Status.FAILED, null, error,
                "重试等待被中断: " + describe(error), elapsed, attempts);
    }

    static <T> IdempotentResult<T> superseded(T value, Duration elapsed) {
        return new IdempotentResult<>(Status.SUPERSEDED, value, null,
                "抢占已失效（有效期过期后被其它请求接手），本次结果未标记为已完成", elapsed, 1);
    }

    private static String describe(Throwable error) {
        if (error == null) {
            return "未知原因";
        }
        String text = error.getMessage();
        return text == null || text.isBlank()
                ? error.getClass().getSimpleName()
                : error.getClass().getSimpleName() + ": " + text;
    }

    /** 是否执行成功。 */
    public boolean succeeded() {
        return status == Status.SUCCEEDED;
    }

    /** 是否因幂等键被占用而未执行。 */
    public boolean duplicate() {
        return status == Status.DUPLICATE;
    }

    /** 是否执行失败。 */
    public boolean failed() {
        return status == Status.FAILED;
    }

    /** 是否耗时超出预算。 */
    public boolean timedOut() {
        return status == Status.TIMEOUT;
    }

    /** 动作已完成，但抢占已过期被其它请求接手（结果未标记完成）。 */
    public boolean superseded() {
        return status == Status.SUPERSEDED;
    }

    /** 是否带有异常（含 Error）。 */
    public boolean hasError() {
        return error != null;
    }

    /**
     * 取返回值，非成功状态直接抛错，避免调用方把 null 当成功。
     *
     * @return 动作返回值
     */
    public T requireValue() {
        if (!succeeded()) {
            throw new IllegalStateException(message, error);
        }
        return value;
    }

    /**
     * 取返回值，非成功状态回落给定值。
     *
     * @param fallback 回落值
     * @return 成功时返回动作结果，否则返回回落值
     */
    public T valueOr(T fallback) {
        return succeeded() ? value : fallback;
    }
}
