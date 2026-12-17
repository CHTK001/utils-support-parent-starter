package com.chua.travel.sink;

import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.TimeRawEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 回溯 Sink（SPI 别名 {@code history}）：把数据湖管线处理后的信封追加进时间回溯存储。
 *
 * <p>只负责「写」——查询走独立的 {@code TimeRawEngine} 门户与端点，不复用数据湖的查询面。
 * 引擎由 Spring 装配层在服务端构建后接线（{@link #withEngine}），未接线时
 * {@code write} 返回 false 并告警，不伪造成成功。</p>
 *
 * <p>记录形状：{@code kind=datalake-event}，{@code sourceId=pipelineId}，
 * {@code payload} 存处理后的业务数据，{@code tags} 存 pipelineId / traceId / topics，
 * {@code eventTime} 取信封受理时间。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "history", order = 10)
public class TravelHistorySink implements DataSink {

    /**
     * 日志。
     */
    private static final Logger log = LoggerFactory.getLogger(TravelHistorySink.class);

    private volatile TimeRawEngine engine;

    /**
     * 注入时间回溯引擎。
     *
     * @param engine 引擎
     * @return 当前 Sink
     */
    public TravelHistorySink withEngine(TimeRawEngine engine) {
        this.engine = engine;
        return this;
    }

    @Override
    public String type() {
        return "history";
    }

    @Override
    public void start() {
        log.info("[travel] 回溯 Sink 启动, engine={}", engine == null ? "未注入" : engine.engine());
    }

    @Override
    public void stop() {
        log.info("[travel] 回溯 Sink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        if (envelope == null) {
            return false;
        }
        TimeRawEngine target = engine;
        if (target == null) {
            log.warn("[travel] 回溯 Sink 未注入引擎，拒绝写入 pipelineId={}", envelope.getPipelineId());
            return false;
        }
        try {
            Map<String, String> tags = new LinkedHashMap<>();
            putIfPresent(tags, "pipelineId", envelope.getPipelineId());
            putIfPresent(tags, "traceId", envelope.getTraceId());
            if (envelope.getTopics() != null && !envelope.getTopics().isEmpty()) {
                tags.put("topics", String.join(",", envelope.getTopics()));
            }
            TimeRawRecord record = new TimeRawRecord(0L, "datalake-event",
                    envelope.getPipelineId(), "", "", "", "",
                    null, null, null,
                    Json.toJson(envelope.getParsed() == null ? Map.of() : envelope.getParsed()),
                    envelope.getTimestamp(), System.currentTimeMillis(), 0L, 0L,
                    "", envelope.getTraceId(), "", tags);
            target.append(record);
            return true;
        } catch (Exception e) {
            log.warn("[travel] 回溯 Sink 写入失败 pipelineId={}: {}", envelope.getPipelineId(), e.getMessage());
            return false;
        }
    }

    @Override
    public EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 非空才写标签。
     *
     * @param tags  标签
     * @param key   键
     * @param value 值
     */
    private static void putIfPresent(Map<String, String> tags, String key, String value) {
        if (value != null && !value.isBlank()) {
            tags.put(key, value);
        }
    }
}
