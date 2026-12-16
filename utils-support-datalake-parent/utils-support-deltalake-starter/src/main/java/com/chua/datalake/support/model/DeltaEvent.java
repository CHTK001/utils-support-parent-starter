package com.chua.datalake.support.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 数据湖事件（append-only 历史日志的一行）。
 *
 * <p>{@code seq} 是全局单调序号（落盘时由存储分配），取代原先用毫秒时间戳当位点的语义
 * ——同毫秒多条不再撞位点。{@code eventTime} 是业务发生时刻（源数据自带，没有时与
 * {@code ingestTime} 相同）；{@code ingestTime} 是湖受理时刻，两者分开记，
 * 时间旅行按 {@code ingestTime} 或 {@code seq} 任选其一为界。</p>
 *
 * <p>{@code payload} 是处理后的业务行（与管线 Sink 看到的一致）；
 * {@code raw} 是采集器原始报文（可选，排查清洗丢字段时用）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DeltaEvent {

    /** 全局单调序号（落盘分配，未落盘为 0）。 */
    private long seq;

    /** 追踪标识（与 DataEnvelope.traceId 同口径）。 */
    private String traceId;

    /** 所属管线。 */
    private String pipelineId;

    /** 所属服务（服务级采集时填服务 id，全局采集为空）。 */
    private String serviceId;

    /** 源标识。 */
    private String source;

    /** 主题集合。 */
    private Set<String> topics;

    /** 业务发生时刻。 */
    private LocalDateTime eventTime;

    /** 湖受理时刻（分片键的时间来源）。 */
    private LocalDateTime ingestTime;

    /** 处理后的业务行。 */
    private Map<String, Object> payload;

    /** 采集器原始行（可选）。 */
    private Map<String, Object> raw;

    /** 把 {@code payload} 复制成可变行（落盘前规范化）。 */
    public Map<String, Object> payloadCopy() {
        return payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
    }
}
