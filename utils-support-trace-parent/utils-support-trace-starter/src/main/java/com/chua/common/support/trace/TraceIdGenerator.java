package com.chua.common.support.trace;

/**
 * 追踪标识生成器：产出全局唯一的 {@code traceId} 与节点级 {@code spanId}。
 *
 * <p>门户默认使用 {@link DefaultTraceIdGenerator}；需要与既有体系（如公司 ID 规则）对齐时，
 * 注册自定义实现并通过 {@link TraceFlow#generator(String)} 指定。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TraceIdGenerator {

    /**
     * 生成器名（默认 {@code default}）。
     *
     * @return 名称
     */
    default String name() {
        return "default";
    }

    /**
     * 生成新的链路标识（全局唯一）。
     *
     * @return traceId
     */
    String newTraceId();

    /**
     * 生成节点标识（同一链路内唯一）。
     *
     * @return spanId
     */
    String newSpanId();
}
