package com.chua.questdb.support.sink;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.questdb.support.client.QuestdbHttpClient;
import com.chua.questdb.support.client.QuestdbWriter;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * QuestDB Sink — 把管线数据按 ILP（InfluxDB Line Protocol）写入 QuestDB。
 *
 * <p>与 {@code QuestdbEngine.store} / {@code QuestdbSeriesEngine} 共用同一份
 * {@link QuestdbWriter}：measurement 取 {@code config.measurement}，其次 {@code envelope.pipelineId}，
 * 再其次默认表；{@code config.tags} 指定的列作为 symbol（tag），其余列作为 field。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <p>url 为 QuestDB HTTP 地址（如 {@code http://127.0.0.1:9000}），token/username/password 可选；
 * measurement 缺省按 pipelineId 推导；tags 为逗号分隔的 tag 列名。</p>
 *
 * <p><b>写入语义</b>：逐条同步 flush，失败返回 {@code false} 并记日志（契约要求不抛给管线）；
 * 相同 symbol + 时间戳重写即为覆盖，这是 QuestDB 的 upsert 语义。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("questdb")
public class QuestdbSink implements DataSink {

    /**
     * 默认 measurement
     */
    private static final String DEFAULT_MEASUREMENT = "datalake_event";

    /**
     * 实例级地址
     */
    private volatile String url;

    /**
     * 实例级 token
     */
    private volatile String token;

    /**
     * 实例级用户名/密码
     */
    private volatile String username;
    private volatile String password;

    /**
     * 实例级 measurement 与 tag 列
     */
    private volatile String measurement;
    private volatile String tags;

    /**
     * 写入器（按需创建）
     */
    private volatile QuestdbWriter writer;

    /**
     * 无参构造（SPI）。
     */
    public QuestdbSink() {
    }

    /**
     * 注入已有写入器（宿主复用连接或测试替换外部数据库）。
     *
     * @param writer QuestDB ILP 写入器
     */
    public QuestdbSink(QuestdbWriter writer) {
        this.writer = writer;
    }

    /**
     * 设置实例级地址与凭据。
     *
     * @param url      QuestDB HTTP 地址
     * @param token    HTTP token（可空）
     * @param username 用户名（可空）
     * @param password 密码（可空）
     * @return this
     */
    public QuestdbSink withConnection(String url, String token, String username, String password) {
        this.url = url;
        this.token = token;
        this.username = username;
        this.password = password;
        return this;
    }

    /**
     * 设置实例级 measurement 与 tag 列。
     *
     * @param measurement 缺省 measurement（可空，按 pipelineId 推导）
     * @param tags        逗号分隔的 tag 列名（可空）
     * @return this
     */
    public QuestdbSink withMeasurement(String measurement, String tags) {
        this.measurement = measurement;
        this.tags = tags;
        return this;
    }

    @Override
    public String type() {
        return "questdb";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] QuestdbSink 启动, url={}", url);
    }

    @Override
    public void stop() {
        QuestdbWriter current = this.writer;
        if (current != null) {
            current.close();
        }
        log.info("[datalake-sink] QuestdbSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope == null ? null : envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            log.warn("[datalake-sink] QuestdbSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        QuestdbWriter target = resolveWriter(config);
        if (target == null) {
            log.error("[datalake-sink] QuestdbSink 未配置连接, 数据未写入: traceId={}", envelope.getTraceId());
            return false;
        }
        String measurementName = resolveMeasurement(envelope, config);
        Set<String> tagColumns = resolveTags(config);
        long timestamp = envelope.getTimestamp() > 0 ? envelope.getTimestamp() : System.currentTimeMillis();

        String tagColumn = null;
        String tagValue = null;
        Map<String, Object> columns = Wraps.linkedMap();
        for (Map.Entry<String, Object> entry : parsed.entrySet()) {
            String column = entry.getKey();
            Object value = entry.getValue();
            if (value == null || column.startsWith("_cdc_")) {
                continue;
            }
            if (tagColumns.stream().anyMatch(tag -> tag.equalsIgnoreCase(column))) {
                // QuestDB 的 ILP 一行只接受一个 symbol 列：取第一个命中的 tag
                if (tagColumn == null) {
                    tagColumn = column;
                    tagValue = String.valueOf(value);
                }
                continue;
            }
            columns.put(column, toColumnValue(value));
        }
        if (columns.isEmpty()) {
            log.warn("[datalake-sink] QuestdbSink 无可写入字段: traceId={}", envelope.getTraceId());
            return false;
        }
        try {
            target.write(measurementName, tagColumn, tagValue, columns, timestamp);
            return true;
        } catch (RuntimeException e) {
            log.error("[datalake-sink] QuestdbSink 写入失败: measurement={}, traceId={}, cause={}",
                    measurementName, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 取写入器：已注入优先，否则按配置创建（同一实例复用）。
     */
    private QuestdbWriter resolveWriter(Map<String, Object> config) {
        QuestdbWriter existing = this.writer;
        if (existing != null) {
            return existing;
        }
        String targetUrl = resolve(config, "url", url);
        if (StringUtils.isBlank(targetUrl)) {
            return null;
        }
        synchronized (this) {
            if (this.writer == null) {
                QuestdbHttpClient http = new QuestdbHttpClient(targetUrl,
                        resolve(config, "token", token),
                        resolve(config, "username", username),
                        resolve(config, "password", password));
                if (!http.isConfigured()) {
                    http.close();
                    return null;
                }
                String address = http.address();
                http.close();
                this.writer = new QuestdbWriter(address,
                        resolve(config, "token", token),
                        resolve(config, "username", username),
                        resolve(config, "password", password));
            }
            return this.writer;
        }
    }

    /**
     * 解析 measurement：config → 实例配置 → pipelineId → 默认。
     */
    private String resolveMeasurement(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = resolve(config, "measurement", measurement);
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getPipelineId())) {
            return envelope.getPipelineId();
        }
        return DEFAULT_MEASUREMENT;
    }

    /**
     * 解析 tag 列（逗号分隔）。
     */
    private Set<String> resolveTags(Map<String, Object> config) {
        String raw = resolve(config, "tags", tags);
        Set<String> result = new LinkedHashSet<>();
        if (StringUtils.isBlank(raw)) {
            return result;
        }
        for (String part : raw.split(",")) {
            if (StringUtils.isNotBlank(part)) {
                result.add(part.trim());
            }
        }
        return result;
    }

    /**
     * 读取配置：本次 config 优先。
     */
    private static String resolve(Map<String, Object> config, String key, String fallback) {
        Object value = config == null ? null : config.get(key);
        if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
            return String.valueOf(value);
        }
        return fallback;
    }

    /**
     * 嵌套结构转 JSON 文本，其余原样（数值/布尔由写入器按类型选择 ILP 列类型）。
     */
    private static Object toColumnValue(Object value) {
        if (value instanceof Map || value instanceof Iterable || value instanceof Object[]) {
            return Json.toJson(value);
        }
        return value;
    }
}