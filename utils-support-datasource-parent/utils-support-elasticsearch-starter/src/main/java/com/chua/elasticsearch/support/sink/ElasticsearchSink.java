package com.chua.elasticsearch.support.sink;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;

import java.util.Map;

/**
 * Elasticsearch Sink — 把管线数据写入 ES 索引（datalake {@link DataSink}，SPI 键 {@code elasticsearch}）。
 *
 * <p>逐条 {@code index} 请求而不是 bulk：{@code DataSink.write} 是逐条调用，
 * 攒批需要引入缓冲与超时语义；ES 的 index 接口本身有内部批处理与 refresh 策略，
 * 单条写入的代价可控。需要高吞吐时可在管线层批量后再调用本 Sink（或换 bulk 实现）。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <p>url 为 ES 地址（{@code http(s)://host:9200} 或 {@code es://host:9200}）；
 * index 为目标索引，缺省取 {@code envelope.pipelineId} 再取默认索引；
 * id 可选（缺省由 ES 生成，重复写入不会覆盖除非显式给 id）。</p>
 *
 * <p><b>未实测</b>：本机没有 Elasticsearch 服务端，索引写入的真实链路尚未联调；
 * 单元测试只覆盖未配置降级、SPI 可达与失败返回语义。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("elasticsearch")
public class ElasticsearchSink implements DataSink {

    /**
     * 默认索引名
     */
    private static final String DEFAULT_INDEX = "datalake_event";

    /**
     * 实例级地址
     */
    private volatile String url;

    /**
     * 实例级索引
     */
    private volatile String index;

    /**
     * 客户端（懒创建）
     */
    private volatile ElasticsearchClient client;

    /**
     * 本类创建的 RestClient（关闭时回收）；外部注入的客户端不归本类管
     */
    private volatile RestClient ownedRestClient;

    /**
     * 无参构造（SPI）。
     */
    public ElasticsearchSink() {
    }

    /**
     * 注入已有客户端构造（宿主复用连接，或测试替换外部数据库）。
     *
     * @param client ES 客户端
     */
    public ElasticsearchSink(ElasticsearchClient client) {
        this.client = client;
    }

    /**
     * 设置实例级地址。
     *
     * @param url ES 地址
     * @return this
     */
    public ElasticsearchSink withUrl(String url) {
        this.url = url;
        return this;
    }

    /**
     * 设置实例级索引。
     *
     * @param index 索引名
     * @return this
     */
    public ElasticsearchSink withIndex(String index) {
        this.index = index;
        return this;
    }

    @Override
    public String type() {
        return "elasticsearch";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] ElasticsearchSink 启动, url={}, index={}", url, index);
    }

    @Override
    public void stop() {
        closeClient();
        log.info("[datalake-sink] ElasticsearchSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope == null ? null : envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            log.warn("[datalake-sink] ElasticsearchSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        ElasticsearchClient target = resolveClient(config);
        if (target == null) {
            log.error("[datalake-sink] ElasticsearchSink 未配置地址, 数据未写入: traceId={}",
                    envelope.getTraceId());
            return false;
        }
        String indexName = resolveIndex(envelope, config);
        String id = resolve(config, "id", null);
        try {
            target.index(request -> {
                request.index(indexName).document(parsed);
                if (StringUtils.isNotBlank(id)) {
                    request.id(id);
                }
                return request;
            });
            return true;
        } catch (Exception e) {
            log.error("[datalake-sink] ElasticsearchSink 写入失败: index={}, traceId={}, cause={}",
                    indexName, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 取客户端：已注入优先；否则按配置创建（实例内复用）。
     */
    private ElasticsearchClient resolveClient(Map<String, Object> config) {
        ElasticsearchClient existing = this.client;
        if (existing != null) {
            return existing;
        }
        String targetUrl = resolve(config, "url", url);
        if (StringUtils.isBlank(targetUrl)) {
            return null;
        }
        synchronized (this) {
            if (this.client == null) {
                try {
                    java.net.URI uri = java.net.URI.create(
                            targetUrl.replaceFirst("^(es|elasticsearch)://", "http://"));
                    String scheme = uri.getScheme() == null ? "http" : uri.getScheme();
                    String host = uri.getHost() == null ? "localhost" : uri.getHost();
                    int port = uri.getPort() > 0 ? uri.getPort() : 9200;
                    RestClient restClient = RestClient.builder(new HttpHost(host, port, scheme)).build();
                    this.ownedRestClient = restClient;
                    this.client = new ElasticsearchClient(
                            new RestClientTransport(restClient, new JacksonJsonpMapper()));
                } catch (RuntimeException e) {
                    log.error("[datalake-sink] ElasticsearchSink 客户端创建失败: url={}", targetUrl, e);
                    return null;
                }
            }
            return this.client;
        }
    }

    /**
     * 解析索引：config → 实例配置 → pipelineId → 默认。
     */
    private String resolveIndex(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = resolve(config, "index", index);
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getPipelineId())) {
            return envelope.getPipelineId();
        }
        return DEFAULT_INDEX;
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
     * 关闭本类创建的客户端（注入的客户端不关闭）。
     */
    private void closeClient() {
        RestClient owned = this.ownedRestClient;
        this.ownedRestClient = null;
        this.client = null;
        if (owned != null) {
            try {
                owned.close();
            } catch (Exception e) {
                log.warn("[datalake-sink] ElasticsearchSink 关闭客户端失败: {}", e.getMessage());
            }
        }
    }
}