package com.chua.travel.sink;

import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.TimeRawEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 回溯 Sink（SPI 别名 {@code history}）：把数据湖管线处理后的信封追加进时间回溯存储。
 *
 * <p>只负责「写」——查询走独立的 {@code TimeRawEngine} 门户与端点，不复用数据湖的查询面。
 * 引擎由 Spring 装配层在服务端构建后接线（{@link #withEngine}），未接线时
 * {@code write} 返回 false 并告警，不伪造成成功。</p>
 *
 * <p>记录形状：</p>
 * <ul>
 *   <li>普通数据湖事件：{@code kind=datalake-event}，{@code sourceId=pipelineId}，
 *       {@code payload} 存处理后的业务数据，{@code tags} 存 pipelineId / traceId / topics；</li>
 *   <li>CDC 被动采集事件（信封带 {@code _cdc_op} / {@code _cdc_table} / {@code _cdc_db}，
 *       来自 {@code DebeziumPassiveCollector}）：归一为 {@code kind=db-change}，
 *       保留 {@code before} / {@code after} / {@code changed} 与主键指纹，
 *       使时间回溯页可直接按库表、操作类型与行版本查询。</li>
 * </ul>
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
            Map<String, Object> parsed = envelope.getParsed();
            TimeRawRecord record = isCdcEnvelope(parsed)
                    ? toCdcRecord(envelope, parsed, config == null ? Map.of() : config)
                    : toEventRecord(envelope);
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
     * 是否 CDC 被动采集事件：带 {@code _cdc_op} / {@code _cdc_table} / {@code _cdc_db} 任一键即认。
     */
    private static boolean isCdcEnvelope(Map<String, Object> parsed) {
        if (parsed == null || parsed.isEmpty()) {
            return false;
        }
        return parsed.containsKey("_cdc_op") || parsed.containsKey("_cdc_table") || parsed.containsKey("_cdc_db");
    }

    /**
     * 普通数据湖事件记录。
     */
    private static TimeRawRecord toEventRecord(DataEnvelope envelope) {
        Map<String, String> tags = baseTags(envelope);
        return new TimeRawRecord(0L, "datalake-event",
                envelope.getPipelineId(), "", "", "", "",
                null, null, null,
                Json.toJson(envelope.getParsed() == null ? Map.of() : envelope.getParsed()),
                envelope.getTimestamp(), System.currentTimeMillis(), 0L, 0L,
                "", envelope.getTraceId(), "", tags);
    }

    /**
     * CDC 被动采集事件记录：归一为 db-change，保留行像与逐列差异。
     */
    private static TimeRawRecord toCdcRecord(DataEnvelope envelope, Map<String, Object> parsed, Map<String, Object> config) {
        Map<String, Object> before = mapValue(parsed.get("before"));
        Map<String, Object> after = mapValue(parsed.get("after"));
        Map<String, Object> key = mapValue(parsed.get("_cdc_key"));
        Map<String, Object> keyRow = !after.isEmpty() ? after : before;
        Set<String> pkColumns = pkColumnsOf(parsed, config);
        String pkHash = RowDiffer.pkHash(keyRow, pkColumns);
        if (pkHash.isBlank() && !key.isEmpty()) {
            pkHash = RowDiffer.pkHash(key, new LinkedHashSet<>(key.keySet()));
        }
        long now = System.currentTimeMillis();
        long eventTime = longValue(parsed.get("_cdc_ts"), envelope.getTimestamp() > 0 ? envelope.getTimestamp() : now);
        String sourceId = text(config.get("source-id"));
        if (sourceId.isEmpty()) {
            sourceId = envelope.getPipelineId();
        }
        Map<String, String> tags = baseTags(envelope);
        tags.put("cdc", "1");
        return new TimeRawRecord(0L, "db-change",
                sourceId,
                text(parsed.get("_cdc_db")),
                text(parsed.get("_cdc_table")),
                normalizeOp(text(parsed.get("_cdc_op"))),
                pkHash,
                before, after, RowDiffer.changedMap(before, after),
                text(parsed.get("_cdc_raw")),
                eventTime, now, 0L, 0L,
                text(config.get("actor")),
                envelope.getTraceId(),
                firstText(parsed.get("_cdc_position"), config.get("position")),
                tags);
    }

    /**
     * 公共标签：pipelineId / traceId / topics。
     */
    private static Map<String, String> baseTags(DataEnvelope envelope) {
        Map<String, String> tags = new LinkedHashMap<>();
        putIfPresent(tags, "pipelineId", envelope.getPipelineId());
        putIfPresent(tags, "traceId", envelope.getTraceId());
        if (envelope.getTopics() != null && !envelope.getTopics().isEmpty()) {
            tags.put("topics", String.join(",", envelope.getTopics()));
        }
        return tags;
    }

    /**
     * 主键列：配置 {@code pk-columns} 优先，其次 CDC 键 {@code _cdc_pk} / {@code _cdc_key} 的键集。
     */
    private static Set<String> pkColumnsOf(Map<String, Object> parsed, Map<String, Object> config) {
        Set<String> columns = columnsOf(config.get("pk-columns"));
        if (columns.isEmpty()) {
            columns = columnsOf(config.get("pkColumns"));
        }
        if (columns.isEmpty()) {
            columns = columnsOf(parsed.get("_cdc_pk"));
        }
        if (columns.isEmpty()) {
            Map<String, Object> key = mapValue(parsed.get("_cdc_key"));
            columns.addAll(key.keySet());
        }
        return columns;
    }

    /**
     * 解析列名集合（集合或逗号分隔文本）。
     */
    private static Set<String> columnsOf(Object raw) {
        Set<String> columns = new LinkedHashSet<>();
        if (raw == null) {
            return columns;
        }
        if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    columns.add(String.valueOf(item).trim());
                }
            }
            return columns;
        }
        if (raw instanceof Map<?, ?> map) {
            for (Object item : map.keySet()) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    columns.add(String.valueOf(item).trim());
                }
            }
            return columns;
        }
        for (String part : String.valueOf(raw).split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                columns.add(trimmed);
            }
        }
        return columns;
    }

    /**
     * 操作归一：c/u/d/t 映射为 INSERT/UPDATE/DELETE/TRUNCATE。
     */
    private static String normalizeOp(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "C" -> TimeRawRecord.OP_INSERT;
            case "U" -> TimeRawRecord.OP_UPDATE;
            case "D" -> TimeRawRecord.OP_DELETE;
            case "T" -> "TRUNCATE";
            default -> value;
        };
    }

    /**
     * 对象转行像（保留 null 值，非 Map 返回空表）。
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapValue(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    out.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return out;
        }
        return Map.of();
    }

    /**
     * 非空值转字符串；null/空白返回空串。
     */
    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? "" : text;
    }

    /**
     * 取第一个非空文本。
     */
    private static String firstText(Object first, Object second) {
        String value = text(first);
        return value.isEmpty() ? text(second) : value;
    }

    /**
     * 数值/字符串转毫秒时间戳，无法解析时回落默认值。
     */
    private static long longValue(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                // 非数字时间戳走回落
            }
        }
        return fallback;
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
