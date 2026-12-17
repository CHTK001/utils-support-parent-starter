package com.chua.runtime.spy;

import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceFlow;

import java.util.function.Supplier;

/**
 * 运行时链路便捷入口：被插桩/被增强的代码用它「随手一包」就能加入调用链。
 *
 * <p>只是追踪门户的**薄别名**，不实现任何独立逻辑（唯一实现在 {@link TraceFlow}）：
 * 标识生成、上下文绑定、跨进程传递都由门户负责，运行时侧只提供更好用的调用形状。</p>
 *
 * <pre>
 * // try-with-resources：进入即开子 span，退出自动还原上一层
 * try (RuntimeTrace.Scope scope = RuntimeTrace.scope("OrderService#submit")) {
 *     doWork();
 * }
 *
 * // 有返回值
 * String id = RuntimeTrace.call("UserService#load", () -&gt; loadId());
 *
 * // 跨线程/跨进程
 * String snapshot = RuntimeTrace.traceparent();
 * </pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class RuntimeTrace {

    private RuntimeTrace() {
    }

    /**
     * 当前链路标识。
     *
     * @return traceId，无链路返回 {@code null}
     */
    public static String traceId() {
        return TraceFlow.traceId();
    }

    /**
     * 当前节点标识。
     *
     * @return spanId，无链路返回 {@code null}
     */
    public static String spanId() {
        return TraceFlow.spanId();
    }

    /**
     * 当前链路的 W3C {@code traceparent} 头值（跨进程传递用）。
     *
     * @return 头值，无链路返回 {@code null}
     */
    public static String traceparent() {
        return TraceFlow.injectHeader();
    }

    /**
     * 开启一个作用域：已有链路时派生子节点，否则开启新链路。
     *
     * @param name 业务名称（仅用于可读性，不参与标识生成）
     * @return 作用域，try-with-resources 结束时自动还原上下文
     */
    public static Scope scope(String name) {
        TraceContext parent = TraceFlow.current();
        TraceContext context = parent == null ? TraceFlow.start() : TraceFlow.child(parent);
        TraceFlow.attach(context);
        return new Scope(context, parent);
    }

    /**
     * 在作用域内执行并返回结果。
     *
     * @param name 业务名称
     * @param body 执行体
     * @param <T>  返回值类型
     * @return 执行体返回值
     */
    public static <T> T call(String name, Supplier<T> body) {
        try (Scope ignored = scope(name)) {
            return body.get();
        }
    }

    /**
     * 在作用域内执行。
     *
     * @param name 业务名称
     * @param body 执行体
     */
    public static void run(String name, Runnable body) {
        try (Scope ignored = scope(name)) {
            body.run();
        }
    }

    /**
     * 作用域：持有本次上下文与进入前的上一层上下文，关闭时还原。
     */
    public static final class Scope implements AutoCloseable {

        private final TraceContext context;

        private final TraceContext parent;

        private boolean closed;

        private Scope(TraceContext context, TraceContext parent) {
            this.context = context;
            this.parent = parent;
        }

        /**
         * 本次作用域的上下文。
         *
         * @return 上下文
         */
        public TraceContext context() {
            return context;
        }

        /**
         * 本次作用域的 traceId。
         *
         * @return traceId
         */
        public String traceId() {
            return context.traceId();
        }

        /**
         * 结束作用域并还原上下文（幂等）。
         */
        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (parent == null) {
                TraceFlow.detach();
            } else {
                TraceFlow.attach(parent);
            }
        }
    }
}
