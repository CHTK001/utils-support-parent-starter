package com.chua.nitrite.support.sink;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.nitrite.support.engine.NitriteEngine;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Nitrite Sink — 把管线数据写进嵌入式文档库文件（datalake {@link DataSink}，SPI 键 {@code nitrite}）。
 *
 * <p><b>直接复用 {@link NitriteEngine}</b>：它的 {@code DocumentStore.insert(collection, document)}
 * 已经处理了「Map → Nitrite Document」的映射，本类只做「配置解析 + 懒打开文件库 + 交给引擎」，
 * 不重写文档映射（同一能力两份实现 = S0）。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <pre>
 * {"type": "nitrite", "path": "./data/nitrite.db", "collection": "datalake_event"}
 * </pre>
 *
 * <p>未配置 {@code collection} 时依次取 {@code envelope.pipelineId}、{@code datalake_event}。
 * 文件库路径必填：未配置时 {@code write} 返回 {@code false}，不落到进程当前目录。</p>
 *
 * <p><b>与其它 Sink 的差异</b>：这是嵌入式库，写入是本地文件事务（无需网络）；
 * 生产上适合离线缓存/边缘落地，不作为集中式数据湖的默认落点。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("nitrite")
public class NitriteSink implements DataSink {

    /**
     * 默认集合名
     */
    private static final String DEFAULT_COLLECTION = "datalake_event";

    /**
     * 引擎（懒创建，持有文件库）
     */
    private volatile NitriteEngine engine;

    /**
     * 实例级数据库文件路径与集合名
     */
    private volatile String path;
    private volatile String collection;

    /**
     * 无参构造（SPI）。
     */
    public NitriteSink() {
    }

    /**
     * 设置实例级文件路径与集合名。
     *
     * @param path       数据库文件路径
     * @param collection 集合名（可空，按 pipelineId 推导）
     * @return this
     */
    public NitriteSink withFile(String path, String collection) {
        this.path = path;
        this.collection = collection;
        return this;
    }

    @Override
    public String type() {
        return "nitrite";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] NitriteSink 启动, path={}, collection={}", path, collection);
    }

    @Override
    public void stop() {
        NitriteEngine current = this.engine;
        this.engine = null;
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException e) {
                log.warn("[datalake-sink] NitriteSink 关闭失败: {}", e.getMessage());
            }
        }
        log.info("[datalake-sink] NitriteSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope == null ? null : envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            log.warn("[datalake-sink] NitriteSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        String filePath = resolve(config, "path", path);
        if (StringUtils.isBlank(filePath)) {
            log.error("[datalake-sink] NitriteSink 未配置 path, 数据未写入: traceId={}", envelope.getTraceId());
            return false;
        }
        Map<String, Object> document = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : parsed.entrySet()) {
            // CDC 元数据列不属于业务文档
            if (entry.getKey().startsWith("_cdc_") || entry.getValue() == null) {
                continue;
            }
            document.put(entry.getKey(), toDocumentValue(entry.getValue()));
        }
        if (document.isEmpty()) {
            log.warn("[datalake-sink] NitriteSink 无可写入字段: traceId={}", envelope.getTraceId());
            return false;
        }
        try {
            NitriteEngine target = ensureEngine(filePath);
            target.insert(resolveCollection(envelope, config), document);
            return true;
        } catch (Exception e) {
            log.error("[datalake-sink] NitriteSink 写入失败: path={}, traceId={}, cause={}",
                    filePath, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 懒打开文件库（同一实例复用）。
     */
    private NitriteEngine ensureEngine(String filePath) {
        NitriteEngine existing = this.engine;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (this.engine == null) {
                NitriteEngine created = new NitriteEngine();
                created.addDataSource("default", filePath);
                this.engine = created;
            }
            return this.engine;
        }
    }

    /**
     * 目标集合：config → 实例配置 → pipelineId → 默认。
     */
    private String resolveCollection(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = resolve(config, "collection", collection);
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getPipelineId())) {
            return envelope.getPipelineId();
        }
        return DEFAULT_COLLECTION;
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
     * 文档取值：嵌套结构转 JSON 文本（Nitrite 支持 Map 嵌套，但统一文本更稳、便于检索）。
     */
    private static Object toDocumentValue(Object value) {
        if (value instanceof Map || value instanceof Iterable || value instanceof Object[]) {
            return Json.toJson(value);
        }
        return value;
    }
}