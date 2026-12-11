package com.chua.influxdb.support.sink;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * InfluxDB Sink — 把管线数据按行协议（Line Protocol）写入 InfluxDB。
 *
 * <p>走 HTTP 而不引客户端：写入接口（v2 {@code /api/v2/write}、v3 {@code /api/v3/write_lp}）
 * 是稳定 HTTP 面，用 JDK {@link HttpClient} 即可，与本模块管理面
 * {@code InfluxdbClientProvider} 的 HTTP 风格一致。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <p>type=influxdb，url 为 InfluxDB 地址（如 {@code http://127.0.0.1:8086}）；
 * v2 需 bucket + org，v3 需 database；token 为 API Token。
 * measurement 缺省取 pipelineId 再取默认表；tags 为逗号分隔的 tag 列名，
 * 其余列作 field。</p>
 *
 * <p>未在 {@code tags} 里的列一律作为 field（数值/布尔/字符串按类型写），
 * 嵌套结构转 JSON 字符串落 field。行协议的特殊字符（逗号/空格/等号/引号/反斜杠）
 * 统一转义，避免注入与解析歧义。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("influxdb")
public class InfluxdbSink implements DataSink {

    /**
     * 默认测量名
     */
    private static final String DEFAULT_MEASUREMENT = "datalake_event";

    /**
     * HTTP 超时
     */
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

    /**
     * JDK HTTP 客户端
     */
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();

    /**
     * 实例级配置（config 可逐次覆盖）
     */
    private volatile String url;
    private volatile String version = "v2";
    private volatile String bucket;
    /**
     * v2 组织名（字段名不能叫 org：会遮蔽 lombok 生成的 org.slf4j.Logger，导致 @Slf4j 编译失败）
     */
    private volatile String orgName;
    private volatile String database;
    private volatile String token;
    private volatile String measurement;
    private volatile String tags;

    /**
     * 通过实例级配置构造（宿主也可直接 new 后 setter）。
     */
    public InfluxdbSink() {
    }

    /**
     * 设置实例级地址。
     *
     * @param url 如 {@code http://127.0.0.1:8086}
     * @return this
     */
    public InfluxdbSink withUrl(String url) {
        this.url = url;
        return this;
    }

    /**
     * 设置版本（v2 / v3）。
     *
     * @param version 版本
     * @return this
     */
    public InfluxdbSink withVersion(String version) {
        this.version = version;
        return this;
    }

    /**
     * 设置 v2 的 bucket / org 与 token。
     *
     * @param bucket 桶名
     * @param org    组织名
     * @param token  API token
     * @return this
     */
    public InfluxdbSink withV2(String bucket, String orgName, String token) {
        this.bucket = bucket;
        this.orgName = orgName;
        this.token = token;
        return this;
    }

    /**
     * 设置 v3 的 database 与 token。
     *
     * @param database 数据库名
     * @param token    API token
     * @return this
     */
    public InfluxdbSink withV3(String database, String token) {
        this.version = "v3";
        this.database = database;
        this.token = token;
        return this;
    }

    /**
     * 设置实例级测量名与 tag 列。
     *
     * @param measurement 测量名（缺省按 pipelineId 推导）
     * @param tags        逗号分隔的 tag 列名，可为空
     * @return this
     */
    public InfluxdbSink withMeasurement(String measurement, String tags) {
        this.measurement = measurement;
        this.tags = tags;
        return this;
    }

    @Override
    public String type() {
        return "influxdb";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] InfluxdbSink 启动, url={}, version={}", url, version);
    }

    @Override
    public void stop() {
        log.info("[datalake-sink] InfluxdbSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope == null ? null : envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            log.warn("[datalake-sink] InfluxdbSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        String baseUrl = resolve(config, "url", url);
        if (StringUtils.isBlank(baseUrl)) {
            log.error("[datalake-sink] InfluxdbSink 未配置地址, 数据未写入: traceId={}", envelope.getTraceId());
            return false;
        }
        String targetVersion = resolve(config, "version", version);
        String measurementName = resolveMeasurement(envelope, config);
        Set<String> tagColumns = resolveTags(config);
        long timestamp = envelope.getTimestamp() > 0 ? envelope.getTimestamp() : System.currentTimeMillis();

        String line = buildLineProtocol(measurementName, parsed, tagColumns, timestamp);
        if (line == null) {
            log.warn("[datalake-sink] InfluxdbSink 无可写入字段: traceId={}", envelope.getTraceId());
            return false;
        }
        try {
            URI uri = buildWriteUri(baseUrl, targetVersion, config);
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(HTTP_TIMEOUT)
                    .header("Content-Type", "text/plain; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(line, StandardCharsets.UTF_8));
            String apiToken = resolve(config, "token", token);
            if (StringUtils.isNotBlank(apiToken)) {
                builder.header("Authorization", "Token " + apiToken);
            }
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return true;
            }
            log.error("[datalake-sink] InfluxdbSink 写入失败: status={}, body={}, traceId={}",
                    response.statusCode(), response.body(), envelope.getTraceId());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("[datalake-sink] InfluxdbSink 写入被中断: traceId={}", envelope.getTraceId(), e);
            return false;
        } catch (Exception e) {
            log.error("[datalake-sink] InfluxdbSink 写入异常: traceId={}, cause={}",
                    envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 构造写入地址：v2 {@code /api/v2/write?org&bucket&precision=ms}，
     * v3 {@code /api/v3/write_lp?db&precision=millisecond}。
     */
    private URI buildWriteUri(String baseUrl, String targetVersion, Map<String, Object> config) {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if ("v3".equalsIgnoreCase(targetVersion)) {
            String db = resolve(config, "database", database);
            if (StringUtils.isBlank(db)) {
                throw new IllegalStateException("InfluxDB v3 写入需要 database 配置");
            }
            return URI.create(base + "/api/v3/write_lp?db=" + encode(db) + "&precision=millisecond");
        }
        String bucketName = resolve(config, "bucket", bucket);
        String orgValue = resolve(config, "org", orgName);
        if (StringUtils.isBlank(bucketName) || StringUtils.isBlank(orgValue)) {
            throw new IllegalStateException("InfluxDB v2 写入需要 bucket 与 org 配置");
        }
        return URI.create(base + "/api/v2/write?org=" + encode(orgValue)
                + "&bucket=" + encode(bucketName) + "&precision=ms");
    }

    /**
     * 构造行协议：{@code measurement,tag=v field=1.0,field2="s" <ms>}。
     *
     * @return 行协议文本；无可用字段时 null
     */
    private static String buildLineProtocol(String measurement, Map<String, Object> parsed,
                                            Set<String> tagColumns, long timestamp) {
        StringBuilder tags = new StringBuilder();
        StringBuilder fields = new StringBuilder();
        for (Map.Entry<String, Object> entry : parsed.entrySet()) {
            String column = entry.getKey();
            Object value = entry.getValue();
            if (value == null || column.startsWith("_cdc_")) {
                continue;
            }
            if (tagColumns.stream().anyMatch(tag -> tag.equalsIgnoreCase(column))) {
                tags.append(',').append(escapeKey(column)).append('=')
                        .append(escapeKey(String.valueOf(value)));
                continue;
            }
            String fieldValue = toFieldValue(value);
            if (fieldValue == null) {
                continue;
            }
            if (fields.length() > 0) {
                fields.append(',');
            }
            fields.append(escapeKey(column)).append('=').append(fieldValue);
        }
        if (fields.length() == 0) {
            return null;
        }
        return escapeKey(measurement) + tags + " " + fields + " " + timestamp;
    }

    /**
     * 字段值转行协议：整数带 {@code i} 后缀、浮点原样、布尔小写、字符串加引号并转义。
     */
    private static String toFieldValue(Object value) {
        if (value instanceof Integer || value instanceof Long
                || value instanceof Short || value instanceof Byte) {
            return value + "i";
        }
        if (value instanceof Number number) {
            return String.valueOf(number.doubleValue());
        }
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        String text = value instanceof Map || value instanceof Iterable || value instanceof Object[]
                ? Json.toJson(value)
                : String.valueOf(value);
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /**
     * 转义行协议标识符（measurement / tag key / tag value / field key）：
     * 逗号、空格、等号前加反斜杠。
     */
    private static String escapeKey(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (char ch : raw.toCharArray()) {
            if (ch == ',' || ch == ' ' || ch == '=') {
                sb.append('\\');
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    /**
     * 解析 tag 列（逗号分隔，忽略空白）。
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
     * 解析测量名：config → 实例配置 → pipelineId → 默认。
     */
    private String resolveMeasurement(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = resolve(config, "measurement", measurement);
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (envelope.getPipelineId() != null && !envelope.getPipelineId().isBlank()) {
            return envelope.getPipelineId();
        }
        return DEFAULT_MEASUREMENT;
    }

    /**
     * 读取配置：本次 config 优先，其次实例值。
     */
    private static String resolve(Map<String, Object> config, String key, String fallback) {
        Object value = config == null ? null : config.get(key);
        if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
            return String.valueOf(value);
        }
        return fallback;
    }

    /**
     * URL 编码查询参数值。
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}