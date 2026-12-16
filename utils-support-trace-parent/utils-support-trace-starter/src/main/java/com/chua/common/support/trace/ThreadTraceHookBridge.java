package com.chua.common.support.trace;

import com.chua.common.support.concurrent.threadflow.ThreadTraceHook;
import com.chua.common.support.spi.annotations.Spi;

/**
 * {@link ThreadTraceHook} 的门户实现：让 {@code ThreadFlow} 的每个任务都带上提交线程的链路。
 *
 * <p>无活动链路时 {@link #capture()} 返回 {@code null}，门面据此跳过包装，任务行为不变。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("trace")
public class ThreadTraceHookBridge implements ThreadTraceHook {

    @Override
    public Object capture() {
        return TraceFlow.current();
    }

    @Override
    public void restore(Object context) {
        if (context instanceof TraceContext traceContext) {
            TraceFlow.attach(traceContext);
        }
    }

    @Override
    public void detach() {
        TraceFlow.detach();
    }
}
