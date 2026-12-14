package com.chua.datalake.support.collector;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.datalake.support.spi.collection.RowParser;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 轮询型主动采集器基类：调度、映射与计数共用，子类只实现 {@link #fetch(Map)}。
 *
 * <p>TCP/UDP/HTTP/Engine 四种默认主动采集器共用本基类，避免四份调度与失败语义。
 * 每轮 fetch 返回行列表，空列表只记 tick 不投递；单轮异常只计数不打断调度。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
abstract class AbstractPollingCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 默认轮询间隔（毫秒）。
     */
    protected static final long DEFAULT_INTERVAL_MILLIS = 5_000L;

    /**
     * 缺省解析器名（与现行行为一致：像 JSON 才展开）。
     */
    public static final String DEFAULT_PARSER = "json";

    volatile String source = protocol().toLowerCase();

    volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    /**
     * 解析器配置名（{@code parser} 配置项，缺省 {@link #DEFAULT_PARSER}）。
     */
    volatile String parserName = DEFAULT_PARSER;

    /**
     * 脚本解析路径（{@code parserScript} 配置项；非空时走脚本解析，优先于 {@link #parserName}）。
     */
    volatile String parserScript;

    /**
     * 脚本解析引擎（{@code parserEngine} 配置项，缺省 {@link com.chua.datalake.support.collector.parser.ScriptRowParser#DEFAULT_ENGINE}）。
     */
    volatile String parserEngine;

    /**
     * 脚本解析模式（{@code parserMode} 配置项，{@code script}/{@code bean}，{@code glue} 同 bean）。
     */
    volatile String parserMode;

    /**
     * 已解析的解析器实例（start 时按名取，未配 parser 时为 null 走子类现行解析）。
     */
    private volatile RowParser rowParser;

    volatile DataHandler handler;

    private volatile ScheduledExecutorService scheduler;

    private volatile boolean running;

    private final Map<String, String> topicToPipeline = new ConcurrentHashMap<>();

    private final Set<String> subscribedTopics = new CopyOnWriteArraySet<>();

    final AtomicLong tickCount = new AtomicLong();

    final AtomicLong receivedCount = new AtomicLong();

    final AtomicLong eventCount = new AtomicLong();

    final AtomicLong failureCount = new AtomicLong();

    final AtomicLong skippedCount = new AtomicLong();

    volatile String lastError;

    /**
     * 拉取一批行。
     *
     * @param context 上下文（含 source/tick/timestamp）
     * @return 行列表，空表示本轮无数据
     * @throws Exception 拉取失败
     */
    abstract List<Map<String, Object>> fetch(Map<String, Object> context) throws Exception;

    /**
     * 扩展状态键（子类补充目标地址等）。
     *
     * @return 附加状态，默认空
     */
    Map<String, Object> extraStatus() {
        return Map.of();
    }

    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = textOf(config, "source");
        if (text != null) {
            source = text;
        }
        text = textOf(config, "parser");
        if (text != null) {
            parserName = text;
        }
        text = textOf(config, "parserScript");
        if (text != null) {
            parserScript = text;
        }
        text = textOf(config, "parserEngine");
        if (text != null) {
            parserEngine = text;
        }
        text = textOf(config, "parserMode");
        if (text != null) {
            parserMode = text;
        }
        Long millis = longOf(config, "interval");
        if (millis == null) {
            millis = longOf(config, "intervalMillis");
        }
        if (millis != null && millis > 0) {
            intervalMillis = millis;
        }
        applyConfig(config);
    }

    /**
     * 是否已显式配了解析器（配了 {@code parser} 项才走 RowParser，未配走子类现行解析）。
     *
     * @return true 表示走解析层
     */
    boolean parserConfigured() {
        return rowParser != null;
    }

    /**
     * 按行载荷过解析层（未配解析器时返回 null，调用方走现行解析）。
     *
     * @param lines   文本行
     * @param context 上下文
     * @return 行列表；未配解析器返回 null
     */
    List<Map<String, Object>> parseLinesViaParser(List<String> lines, Map<String, Object> context) {
        RowParser current = rowParser;
        return current == null ? null : current.parseLines(lines, context);
    }

    /**
     * 整包载荷过解析层（未配解析器时返回 null，调用方走现行解析）。
     *
     * @param payload 原始字节
     * @param context 上下文
     * @return 行列表；未配解析器返回 null
     */
    List<Map<String, Object>> parseWholeViaParser(byte[] payload, Map<String, Object> context) {
        RowParser current = rowParser;
        return current == null ? null : current.parseWhole(payload, context);
    }

    /**
     * 子类专属配置注入。
     *
     * @param config 配置表
     */
    void applyConfig(Map<String, Object> config) {
    }

    @Override
    public void start(int port) {
        if (running) {
            return;
        }
        validateConfig();
        resolveRowParser();
        running = true;
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "datalake-" + protocol().toLowerCase() + "-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-{}] 已启动: source={}, interval={}ms", protocol(), source, intervalMillis);
        onStarted();
    }

    /**
     * 启动前校验（子类覆盖，缺配置时抛可读异常）。
     */
    void validateConfig() {
    }

    /**
     * 启动后回调（子类可在此打开连接等）。
     */
    void onStarted() {
    }

    /**
     * 停止时回调（子类可在此关闭连接等）。
     */
    void onStopped() {
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService current = scheduler;
        scheduler = null;
        if (current != null) {
            current.shutdownNow();
        }
        try {
            onStopped();
        } catch (Throwable ignored) {
            // 停止回调失败不打断主流程
        }
        log.info("[datalake-{}] 已停止: events={}, failures={}", protocol(), eventCount.get(), failureCount.get());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void registerMapping(String topic, String pipelineId) {
        if (blank(topic) || blank(pipelineId)) {
            return;
        }
        topicToPipeline.put(topic, pipelineId);
        subscribedTopics.add(topic);
    }

    @Override
    public void unregisterMapping(String topic) {
        if (blank(topic)) {
            return;
        }
        topicToPipeline.remove(topic);
        subscribedTopics.remove(topic);
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(topicToPipeline);
    }

    @Override
    public Set<String> subscribedTopics() {
        return Set.copyOf(subscribedTopics);
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    /**
     * 按配置名解析 RowParser：显式配了 {@code parser} 才解析取实例；
     * 未配保持 null（走子类现行解析，行为逐字不变）；配了取不到则启动失败，不静默回落。
     *
     * <p>脚本直走：配了 {@code parserScript} 时优先于 {@code parser} 名，
     * 直接建脚本解析器并把三键整表透传给它，不查注册表。</p>
     */
    private void resolveRowParser() {
        if (parserScript != null && !parserScript.isBlank()) {
            com.chua.datalake.support.collector.parser.ScriptRowParser scriptParser =
                    new com.chua.datalake.support.collector.parser.ScriptRowParser();
            java.util.Map<String, Object> scriptConfig = new java.util.LinkedHashMap<>();
            scriptConfig.put("parserScript", parserScript);
            scriptConfig.put("parserEngine", parserEngine);
            scriptConfig.put("parserMode", parserMode);
            scriptParser.configure(scriptConfig);
            rowParser = scriptParser;
            return;
        }
        if (parserName == null || DEFAULT_PARSER.equals(parserName)) {
            return;
        }
        java.util.Map<String, Object> fullConfig = new java.util.LinkedHashMap<>();
        fullConfig.put("parserScript", parserScript);
        fullConfig.put("parserEngine", parserEngine);
        fullConfig.put("parserMode", parserMode);
        RowParser found = lookupRowParser(parserName);
        if (found == null) {
            throw new IllegalStateException("未找到行解析器实现: " + parserName
                    + "（请检查 RowParser SPI 索引，或去掉 parser 配置走缺省 json 现行口径）");
        }
        found.configure(fullConfig);
        rowParser = found;
    }

    private static RowParser lookupRowParser(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            RowParser found = ServiceProvider.of(RowParser.class).getExtension(name);
            if (found != null) {
                return found;
            }
        } catch (RuntimeException ignored) {
            // 按名未命中走小写重试
        }
        String lower = name.trim().toLowerCase(java.util.Locale.ROOT);
        if (!lower.equals(name)) {
            try {
                return ServiceProvider.of(RowParser.class).getExtension(lower);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", protocol());
        status.put("running", running);
        status.put("source", source);
        status.put("parser", rowParser == null ? null : rowParser.name());
        status.put("parserScript", parserScript);
        status.put("parserEngine", parserEngine);
        status.put("parserMode", parserMode);
        status.put("intervalMillis", intervalMillis);
        status.put("mappings", Map.copyOf(topicToPipeline));
        status.putAll(extraStatus());
        status.put("ticks", tickCount.get());
        status.put("eventCount", eventCount.get());
        status.put("received", receivedCount.get());
        status.put("delivered", eventCount.get());
        status.put("failureCount", failureCount.get());
        status.put("skippedCount", skippedCount.get());
        status.put("lastError", lastError);
        return status;
    }

    /**
     * 单轮轮询：异常不外抛。
     */
    void tickQuietly() {
        if (!running) {
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-{}] 轮询失败: {}", protocol(), t.getMessage());
        }
    }

    /**
     * 执行一轮拉取并投递。
     */
    void tick() throws Exception {
        tickCount.incrementAndGet();
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("source", source);
        context.put("tick", tickCount.get());
        context.put("timestamp", System.currentTimeMillis());
        List<Map<String, Object>> rows = fetch(context);
        if (rows == null || rows.isEmpty()) {
            return;
        }
        receivedCount.addAndGet(rows.size());
        String pipelineId = resolvePipeline();
        if (pipelineId == null || handler == null) {
            skippedCount.addAndGet(rows.size());
            return;
        }
        long now = System.currentTimeMillis();
        for (Map<String, Object> row : rows) {
            try {
                DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(row));
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(now);
                envelope.setTopics(Set.of(protocol().toLowerCase()));
                envelope.setTraceId(protocol().toLowerCase() + "-" + (eventCount.get() + 1));
                envelope.addTrace("[" + protocol() + "] source=" + source);
                handler.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-{}] 行投递失败: {}", protocol(), t.getMessage());
            }
        }
    }

    /**
     * 解析源对应的管线。
     *
     * @return 管线标识，未绑定返回 null
     */
    String resolvePipeline() {
        String exact = topicToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return topicToPipeline.size() == 1 ? topicToPipeline.values().iterator().next() : null;
    }

    static String textOf(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    static Long longOf(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer intOf(Map<String, Object> config, String key) {
        Long value = longOf(config, key);
        return value == null ? null : value.intValue();
    }

    static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
