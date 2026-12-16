package com.chua.common.support.trace;

import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * 线程级追踪上下文持有者：把 {@link TraceContext} 绑定到当前线程，并提供成对的绑定/恢复包装。
 *
 * <p>只做 ThreadLocal 存取，不感知任何外部体系；与 MDC/SkyWalking 等体系的同步由
 * {@link TraceSource#inject(TraceContext)} 完成（见 {@link TraceFlow#attach(TraceContext)}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class TraceContextHolder {

    /**
     * 当前线程上下文
     */
    private static final ThreadLocal<TraceContext> CURRENT = new ThreadLocal<>();

    private TraceContextHolder() {
    }

    /**
     * 取当前线程上下文。
     *
     * @return 上下文，未绑定返回 {@code null}
     */
    public static TraceContext get() {
        return CURRENT.get();
    }

    /**
     * 绑定上下文。
     *
     * @param context 上下文，{@code null} 等价于清除
     */
    public static void set(TraceContext context) {
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
        }
    }

    /**
     * 清除当前线程上下文。
     */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * 在绑定上下文的作用域内执行并返回值，结束后恢复原上下文（不泄漏到调用方线程）。
     *
     * @param context 本次绑定的上下文
     * @param action  执行体
     * @param <T>     返回值类型
     * @return 执行体返回值
     */
    public static <T> T supply(TraceContext context, Supplier<T> action) {
        TraceContext previous = CURRENT.get();
        CURRENT.set(context);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /**
     * 在绑定上下文的作用域内执行，结束后恢复原上下文。
     *
     * @param context 本次绑定的上下文
     * @param action  执行体
     */
    public static void run(TraceContext context, Runnable action) {
        supply(context, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 包装为「执行时绑定上下文、结束恢复」的 Runnable。
     *
     * @param context 上下文
     * @param task    任务
     * @return 包装后任务
     */
    public static Runnable wrap(TraceContext context, Runnable task) {
        return () -> run(context, task);
    }

    /**
     * 包装为「执行时绑定上下文、结束恢复」的 Callable。
     *
     * @param context 上下文
     * @param task    任务
     * @param <T>     结果类型
     * @return 包装后任务
     */
    public static <T> Callable<T> wrap(TraceContext context, Callable<T> task) {
        return () -> supply(context, () -> {
            try {
                return task.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }
}
