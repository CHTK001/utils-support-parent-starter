package com.chua.bacnet.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * BACnet/IP 主动采集器：按固定间隔单播 ReadProperty 读取对象点位。
 *
 * <pre>{@code
 * {"type":"bacnet","kind":"active","sources":["bacnet-line1"],"config":{
 *   "host":"192.168.1.30","port":47808,"interval":5000,
 *   "points":[
 *     {"name":"供温","objectType":"analogInput","instance":1,"property":"presentValue"},
 *     {"name":"阀门","objectType":"analogOutput","instance":2,"property":"presentValue"}
 *   ]}}
 * }</pre>
 *
 * <p>点位：{@code name}（行标识，缺省 {@code p<n>}）、{@code objectType}（{@code analogInput} /
 * {@code analogOutput} / {@code analogValue} / {@code binaryInput} / {@code binaryOutput} /
 * {@code binaryValue} / {@code device}，缺省 analogInput）、{@code instance}（实例号）、
 * {@code property}（{@code presentValue} / {@code objectName} / {@code statusFlags}，缺省 presentValue）。</p>
 *
 * <p>每轮新建 UDP socket（短连接），单点失败只计失败并继续。被动采集需要本进程充当 BACnet 设备
 * 并接受 WriteProperty / COV 订阅，当前未实现（见 §6）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("bacnet")
public class BacnetActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "BACNET";

    /**
     * 缺省轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 5_000L;

    private volatile String host = "127.0.0.1";

    private volatile int port = BacnetSetting.DEFAULT_PORT;

    private volatile int timeout = BacnetSetting.DEFAULT_TIMEOUT;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String source = "bacnet";

    private volatile List<Map<String, Object>> points = List.of();

    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile ScheduledExecutorService scheduler;

    private volatile DataHandler handler;

    private final Map<String, String> sourceToPipeline = new ConcurrentHashMap<>();

    private final Set<String> subscribedSources = new CopyOnWriteArraySet<>();

    private final AtomicLong tickCount = new AtomicLong();

    private final AtomicLong receivedCount = new AtomicLong();

    private final AtomicLong eventCount = new AtomicLong();

    private final AtomicLong failureCount = new AtomicLong();

    private final AtomicLong skippedCount = new AtomicLong();

    private volatile String lastError;

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return port;
    }

    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = textOf(config, "host");
        if (text != null) {
            host = text;
        }
        Integer value = intOf(config, "port");
        if (value != null && value > 0) {
            port = value;
        }
        value = intOf(config, "timeout");
        if (value != null && value > 0) {
            timeout = value;
        }
        Long millis = longOf(config, "interval");
        if (millis == null) {
            millis = longOf(config, "intervalMillis");
        }
        if (millis != null && millis > 0) {
            intervalMillis = millis;
        }
        text = textOf(config, "source");
        if (text != null) {
            source = text;
        }
        Object rawPoints = config.get("points");
        if (rawPoints instanceof List<?> list) {
            List<Map<String, Object>> parsed = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> point = new LinkedHashMap<>();
                    map.forEach((k, v) -> point.put(String.valueOf(k), v));
                    parsed.add(point);
                }
            }
            points = List.copyOf(parsed);
        }
    }

    @Override
    public void start(int port) {
        if (running.get()) {
            return;
        }
        if (points.isEmpty()) {
            throw new IllegalStateException("BACnet 采集器至少需要一个点位（points）");
        }
        running.set(true);
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "datalake-bacnet-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-bacnet] 已启动: {}:{}, points={}, interval={}ms, source={}",
                host, port, points.size(), intervalMillis, source);
    }

    @Override
    public void stop() {
        if (!running.getAndSet(false)) {
            return;
        }
        ScheduledExecutorService current = scheduler;
        scheduler = null;
        if (current != null) {
            current.shutdownNow();
        }
        log.info("[datalake-bacnet] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public void registerMapping(String topic, String pipelineId) {
        if (blank(topic) || blank(pipelineId)) {
            return;
        }
        sourceToPipeline.put(topic, pipelineId);
        subscribedSources.add(topic);
    }

    @Override
    public void unregisterMapping(String topic) {
        if (blank(topic)) {
            return;
        }
        sourceToPipeline.remove(topic);
        subscribedSources.remove(topic);
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(sourceToPipeline);
    }

    @Override
    public Set<String> subscribedTopics() {
        return Set.copyOf(subscribedSources);
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", PROTOCOL);
        status.put("running", running.get());
        status.put("source", source);
        status.put("host", host);
        status.put("port", port);
        status.put("intervalMillis", intervalMillis);
        status.put("points", points.size());
        status.put("mappings", Map.copyOf(sourceToPipeline));
        status.put("ticks", tickCount.get());
        status.put("received", receivedCount.get());
        status.put("delivered", eventCount.get());
        status.put("eventCount", eventCount.get());
        status.put("failureCount", failureCount.get());
        status.put("skippedCount", skippedCount.get());
        status.put("lastError", lastError);
        return status;
    }

    private void tickQuietly() {
        if (!running.get()) {
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-bacnet] 轮询失败: {}", t.getMessage());
        }
    }

    private void tick() {
        tickCount.incrementAndGet();
        List<Map<String, Object>> rows = new ArrayList<>(points.size());
        int pointFailures = 0;
        try (BacnetClient client = new BacnetClient(BacnetSetting.of(host).setPort(port).setTimeout(timeout))) {
            client.open();
            for (int i = 0; i < points.size(); i++) {
                Map<String, Object> point = points.get(i);
                try {
                    rows.add(readPoint(client, point, i));
                } catch (Exception e) {
                    pointFailures++;
                    lastError = "point[" + i + "]: " + e.getMessage();
                    log.warn("[datalake-bacnet] 点位读取失败 {}: {}", pointName(point, i), e.getMessage());
                }
            }
        } catch (Exception e) {
            failureCount.incrementAndGet();
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("[datalake-bacnet] 连接失败: {}", e.getMessage());
            return;
        }
        if (pointFailures > 0) {
            failureCount.addAndGet(pointFailures);
        }
        if (rows.isEmpty()) {
            return;
        }
        receivedCount.addAndGet(rows.size());
        String pipelineId = resolvePipeline();
        DataHandler current = handler;
        if (pipelineId == null || current == null) {
            skippedCount.addAndGet(rows.size());
            return;
        }
        long now = System.currentTimeMillis();
        for (Map<String, Object> row : rows) {
            try {
                DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(row));
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(now);
                envelope.setTopics(Set.of("bacnet"));
                envelope.setTraceId("bacnet-" + (eventCount.get() + 1));
                envelope.addTrace("[BACNET] source=" + source + " point=" + row.get("point"));
                current.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-bacnet] 行投递失败: {}", t.getMessage());
            }
        }
    }

    private Map<String, Object> readPoint(BacnetClient client, Map<String, Object> point, int index) throws Exception {
        String objectTypeName = textOf(point, "objectType");
        int objectType = BacnetClient.objectTypeOf(objectTypeName);
        int instance = intOrDefault(point, "instance", 0);
        String propertyName = textOf(point, "property");
        int propertyId = BacnetClient.propertyOf(propertyName);
        Object value = client.readProperty(objectType, instance, propertyId);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("point", pointName(point, index));
        row.put("objectType", objectTypeName == null ? "analogInput" : objectTypeName);
        row.put("objectId", objectType);
        row.put("instance", instance);
        row.put("property", propertyName == null ? "presentValue" : propertyName);
        row.put("value", value);
        row.put("_bacnet_host", host);
        row.put("_bacnet_port", port);
        row.put("_bacnet_timestamp", System.currentTimeMillis());
        return row;
    }

    private String resolvePipeline() {
        String exact = sourceToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return sourceToPipeline.size() == 1 ? sourceToPipeline.values().iterator().next() : null;
    }

    private static String pointName(Map<String, Object> point, int index) {
        String name = textOf(point, "name");
        return name == null ? "p" + (index + 1) : name;
    }

    private static String textOf(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Integer intOf(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intOrDefault(Map<String, Object> config, String key, int fallback) {
        Integer value = intOf(config, key);
        return value == null ? fallback : value;
    }

    private static Long longOf(Map<String, Object> config, String key) {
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

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
