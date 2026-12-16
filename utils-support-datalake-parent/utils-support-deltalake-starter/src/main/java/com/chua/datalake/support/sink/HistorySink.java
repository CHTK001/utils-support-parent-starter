package com.chua.datalake.support.sink;

import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.CollectionUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.model.DeltaEvent;
import com.chua.datalake.support.spi.history.DeltaHistoryStore;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 历史 Sink：管线处理后的信封追加进 deltaLake 事件日志（append-only）。
 *
 * <p>与 {@code JdbcSink}（业务目标表）分工不同：本 Sink 只写历史留痕表，
 * 业务行整体进 {@code payload_json}，不展开列。数据源同样经
 * {@link #withDataSource(DataSource)} 注入（Spring 装配层接线，与 JdbcSink 同口径）；
 * 未注入时返回 {@code false} 并告警，不伪造成功。</p>
 *
 * <p>配置可覆盖：{@code store}（DeltaHistoryStore 实例）、{@code dataSource}、
 * {@code recordRaw}（是否同存原始行，默认 false）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
@Spi(value = "history", order = 10)
public class HistorySink implements DataSink {

    private volatile DeltaHistoryStore store;

    @Override
    public String type() {
        return "history";
    }

    @Override
    public void start() {
        log.info("[delta-history] HistorySink 启动, store={}",
                store == null ? "未注入" : store.getClass().getSimpleName());
    }

    @Override
    public void stop() {
        log.info("[delta-history] HistorySink 停止");
    }

    /**
     * 注入历史存储（Spring 装配层在服务端构建后接线）。
     *
     * @param store 历史存储
     * @return 当前 Sink
     */
    public HistorySink withStore(DeltaHistoryStore store) {
        this.store = store;
        return this;
    }

    /**
     * 经数据源自建 JDBC 历史存储并注入（与 {@link JdbcSink#withDataSource} 同口径）。
     *
     * @param dataSource 宿主数据源
     * @return 当前 Sink
     */
    public HistorySink withDataSource(DataSource dataSource) {
        if (dataSource != null) {
            this.store = new com.chua.datalake.support.history.JdbcDeltaHistoryStore().withDataSource(dataSource);
        }
        return this;
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        if (envelope == null || CollectionUtils.isEmpty(envelope.getParsed())) {
            return false;
        }
        DeltaHistoryStore target = resolveStore(config);
        if (target == null) {
            log.error("[delta-history] HistorySink 未配置历史存储（dataSource/store），事件未留痕: traceId={}",
                    envelope.getTraceId());
            return false;
        }
        DeltaEvent event = toEvent(envelope, config);
        try {
            target.append(event);
            return event.getSeq() > 0;
        } catch (Exception e) {
            log.error("[delta-history] 历史事件写入失败: traceId={}, cause={}",
                    envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public EngineDataSource<?> getDataSource() {
        return null;
    }

    private DeltaHistoryStore resolveStore(Map<String, Object> config) {
        if (config != null) {
            Object fromConfig = config.get("store");
            if (fromConfig instanceof DeltaHistoryStore s) {
                return s;
            }
            Object ds = config.get("dataSource");
            if (ds instanceof DataSource source) {
                return new com.chua.datalake.support.history.JdbcDeltaHistoryStore().withDataSource(source);
            }
        }
        return store;
    }

    /** 信封 → 历史事件：受理时刻双记（eventTime 缺失时与 ingestTime 同值）。 */
    private DeltaEvent toEvent(DataEnvelope envelope, Map<String, Object> config) {
        LocalDateTime ingest = envelope.getTimestamp() > 0
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(envelope.getTimestamp()), ZoneId.systemDefault())
                : LocalDateTime.now();
        boolean recordRaw = config != null && Boolean.TRUE.equals(config.get("recordRaw"));
        Map<String, Object> raw = null;
        if (recordRaw) {
            raw = new LinkedHashMap<>();
            raw.put("_trace", envelope.getTrace());
        }
        return DeltaEvent.builder()
                .traceId(envelope.getTraceId())
                .pipelineId(envelope.getPipelineId())
                .source(config == null ? null : configText(config.get("source")))
                .topics(envelope.getTopics())
                .eventTime(ingest)
                .ingestTime(ingest)
                .payload(envelope.getParsed())
                .raw(raw)
                .build();
    }

    private String configText(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
