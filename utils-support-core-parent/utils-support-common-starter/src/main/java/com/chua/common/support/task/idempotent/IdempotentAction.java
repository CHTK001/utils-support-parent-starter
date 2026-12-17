package com.chua.common.support.task.idempotent;

import java.util.function.Supplier;

/**
 * 幂等执行动作：异步与同步共用同一个动作契约，避免为 Supplier / Runnable 各写一套重载。
 *
 * <p>无返回值场景直接返回 {@code null}，或用 {@link #of(Runnable)} 适配；</p>
 *
 * @param <T> 动作返回值类型
 * @author CH
 * @since 4.0.0.51
 */
@FunctionalInterface
public interface IdempotentAction<T> {

    /**
     * 执行动作。
     *
     * @return 动作返回值，未返回值时可为 null
     */
    T execute();

    /**
     * 由 {@link Supplier} 适配。
     *
     * @param supplier 供应商
     * @param <T>      返回值类型
     * @return 动作
     */
    static <T> IdempotentAction<T> of(Supplier<T> supplier) {
        return supplier::get;
    }

    /**
     * 由 {@link Runnable} 适配（返回 null）。
     *
     * @param runnable 无返回值任务
     * @return 动作
     */
    static IdempotentAction<Void> of(Runnable runnable) {
        return () -> {
            runnable.run();
            return null;
        };
    }
}
