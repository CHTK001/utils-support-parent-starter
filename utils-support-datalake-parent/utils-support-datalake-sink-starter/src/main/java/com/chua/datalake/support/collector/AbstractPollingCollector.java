package com.chua.datalake.support.collector;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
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

    volatile String source = protocol().toLowerCase();

    volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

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

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", protocol());
        status.put("running", running);
        status.put("source", source);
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
