package com.chua.solr.support.sink;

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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Solr Sink — 把管线数据写进 Solr 集合（datalake {@link DataSink}，SPI 键 {@code solr}）。
 *
 * <p>走 Solr 的 JSON 更新端点（{@code /solr/{core}/update/json/docs?commit=true}），
 * 一条 envelope 一个文档；不引 SolrJ，与本模块其它位置一样保持 HTTP 轻依赖。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <pre>
 * {"type": "solr", "url": "http://127.0.0.1:8983/solr", "core": "datalake_event",
 *  "idField": "id"}
 * </pre>
 *
 * <p>未配置 {@code core} 时依次取 {@code envelope.pipelineId}、{@code datalake_event}；
 * 文档缺少 {@code idField}（默认 {@code id}）时用 {@code traceId} 补齐，保证 Solr 能定位文档。</p>
 *
 * <p><b>未实测</b>：本机没有 Solr 实例，真实索引链路未联调；
 * 单元测试用本地 HTTP 桩验证路径、请求体与失败降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("solr")
public class SolrSink implements DataSink {

    /**
     * 默认集合名
     */
    private static final String DEFAULT_CORE = "datalake_event";

    /**
     * 默认文档主键字段
     */
    private static final String DEFAULT_ID_FIELD = "id";

    /**
     * HTTP 超时
     */
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

    /**
     * JDK HTTP 客户端
     */
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(HTTP_TIMEOUT)
            .build();

    /**
     * 实例级地址、集合与主键字段
     */
    private volatile String url;
    private volatile String core;
    private volatile String idField = DEFAULT_ID_FIELD;

    /**
     * 设置实例级地址与集合。
     *
     * @param url  Solr 基础地址（如 {@code http://127.0.0.1:8983/solr}）
     * @param core 集合名
     * @return this
     */
    public SolrSink withUrl(String url, String core) {
        this.url = url;
        this.core = core;
        return this;
    }

    /**
     * 设置文档主键字段名。
     *
     * @param idField 主键字段（默认 id）
     * @return this
     */
    public SolrSink withIdField(String idField) {
        this.idField = StringUtils.isBlank(idField) ? DEFAULT_ID_FIELD : idField;
        return this;
    }

    @Override
    public String type() {
        return "solr";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] SolrSink 启动, url={}, core={}", url, core);
    }

    @Override
    public void stop() {
        log.info("[datalake-sink] SolrSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope == null ? null : envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            log.warn("[datalake-sink] SolrSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        String baseUrl = resolve(config, "url", url);
        if (StringUtils.isBlank(baseUrl)) {
            log.error("[datalake-sink] SolrSink 未配置地址, 数据未写入: traceId={}", envelope.getTraceId());
            return false;
        }
        String coreName = resolveCore(envelope, config);
        String idFieldName = resolve(config, "idField", idField);
        Map<String, Object> document = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : parsed.entrySet()) {
            // CDC 元数据列不属于目标 schema
            if (entry.getKey().startsWith("_cdc_")) {
                continue;
            }
            document.put(entry.getKey(), toDocumentValue(entry.getValue()));
        }
        if (StringUtils.isBlank(idFieldName) || document.get(idFieldName) == null) {
            String id = envelope.getTraceId();
            if (StringUtils.isBlank(id)) {
                id = String.valueOf(envelope.getTimestamp() > 0
                        ? envelope.getTimestamp() : System.currentTimeMillis());
            }
            document.put(StringUtils.isBlank(idFieldName) ? DEFAULT_ID_FIELD : idFieldName, id);
        }
        String body;
        try {
            body = Json.toJson(document);
        } catch (RuntimeException e) {
            log.error("[datalake-sink] SolrSink 序列化失败: traceId={}", envelope.getTraceId(), e);
            return false;
        }
        try {
            URI uri = URI.create(normalizeBase(baseUrl) + "/" + encode(coreName)
                    + "/update/json/docs?commit=true");
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri)
                            .timeout(HTTP_TIMEOUT)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return true;
            }
            log.error("[datalake-sink] SolrSink 写入失败: status={}, body={}, traceId={}",
                    response.statusCode(), response.body(), envelope.getTraceId());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("[datalake-sink] SolrSink 写入被中断: traceId={}", envelope.getTraceId(), e);
            return false;
        } catch (Exception e) {
            log.error("[datalake-sink] SolrSink 写入异常: traceId={}, cause={}",
                    envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 目标集合：config → 实例配置 → pipelineId → 默认。
     */
    private String resolveCore(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = resolve(config, "core", core);
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getPipelineId())) {
            return envelope.getPipelineId();
        }
        return DEFAULT_CORE;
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
     * 去掉末尾斜杠。
     */
    private static String normalizeBase(String baseUrl) {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    /**
     * 文档取值：嵌套结构转 JSON 文本（Solr 动态字段多为字符串），其余原样。
     */
    private static Object toDocumentValue(Object value) {
        if (value instanceof Map || value instanceof Iterable || value instanceof Object[]) {
            return Json.toJson(value);
        }
        return value;
    }

    /**
     * 路径段编码。
     */
    private static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}