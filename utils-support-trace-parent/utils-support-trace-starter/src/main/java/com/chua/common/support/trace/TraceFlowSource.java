package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 门户自有数据来源（{@code flow}）：读写 {@link TraceContextHolder} 的本地绑定。
 *
 * <p>它让既有按 {@link TraceContextProvider} 取上下文的代码（如日志写入）无需改动即可读到
 * 门户绑定的链路；同时作为「无任何外部 APM 时的兜底来源」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"flow", "local"})
public class TraceFlowSource implements TraceSource {

    @Override
    public String name() {
        return "flow";
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public TraceContext current() {
        return TraceContextHolder.get();
    }

    @Override
    public boolean inject(TraceContext context) {
        TraceContextHolder.set(context);
        return true;
    }

    @Override
    public void clear() {
        TraceContextHolder.clear();
    }
}
