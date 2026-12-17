package com.chua.dnp3.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
 * DNP3 主动采集器：按固定间隔读 Class 0 静态数据（二进制输入 / 模拟量输入 / 计数器）并投递管线。
 *
 * <p>与其它工业协议采集器不同，DNP3 的通道是有状态链路（链路层确认 + 重连策略），
 * 因此本采集器在启动后保持一条通道、每轮只发一次 Class 0 读；链路断开由原生层重连，
 * 读失败计一次轮询失败并在下一轮继续。配置示例：</p>
 *
 * <pre>{@code
 * {"type":"dnp3","kind":"active","sources":["dnp3-line1"],"config":{
 *   "host":"192.168.1.40","port":20000,"masterAddress":1,"outstationAddress":10,
 *   "interval":5000,
 *   "points":[
 *     {"name":"总开关","type":"binary","index":0},
 *     {"name":"母线电压","type":"analog","index":2}
 *   ]}}
 * }</pre>
 *
 * <p>{@code points} 可省略：省略时输出 Class 0 读到的全部点，行标识为 {@code <type>[<index>]}。
 * 给出 {@code points} 时只输出匹配的（{@code type} + {@code index}），并用 {@code name} 作为行标识。
 * {@code type} 取值 {@code binary}/{@code analog}/{@code counter}。</p>
 *
 * <p>被动侧不提供：DNP3 从站（outstation）语义是「主站来读我」，不是「设备写我方」，
 * 与被动采集的事件入站口径不符。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("dnp3")
public class Dnp3ActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "DNP3";

    /**
     * 缺省轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 5_000L;

    private volatile String host = "127.0.0.1";

    private volatile int port = Dnp3Setting.DEFAULT_PORT;

    private volatile int masterAddress = Dnp3Setting.DEFAULT_MASTER_ADDRESS;

    private volatile int outstationAddress = Dnp3Setting.DEFAULT_OUTSTATION_ADDRESS;

    private volatile int timeout = Dnp3Setting.DEFAULT_TIMEOUT;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String source = "dnp3";

    private volatile List<Map<String, Object>> points = List.of();

    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile ScheduledExecutorService scheduler;

    private volatile Dnp3Master master;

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
        value = intOf(config, "masterAddress");
        if (value != null) {
            masterAddress = value;
        }
        value = intOf(config, "outstationAddress");
        if (value != null) {
            outstationAddress = value;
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
        validateConfig();
        Dnp3Master created = new Dnp3Master(dnp3Setting());
        try {
            created.connect();
        } catch (Exception e) {
            created.close();
            throw new IllegalStateException("DNP3 连接失败: " + describe(e), e);
        }
        this.master = created;
        running.set(true);
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "datalake-dnp3-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-dnp3] 已启动: {}:{}, master={}, outstation={}, points={}, interval={}ms, source={}",
                host, port, masterAddress, outstationAddress, points.size(), intervalMillis, source);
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
        Dnp3Master currentMaster = master;
        master = null;
        if (currentMaster != null) {
            currentMaster.close();
        }
        log.info("[datalake-dnp3] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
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
        status.put("masterAddress", masterAddress);
        status.put("outstationAddress", outstationAddress);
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

    /**
     * 校验配置：点位（若给出）必须有合法 type 与 index。
     */
    void validateConfig() {
        if (blank(host)) {
            throw new IllegalStateException("DNP3 采集器缺少 host 配置");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalStateException("DNP3 采集器端口非法: " + port);
        }
        for (int i = 0; i < points.size(); i++) {
            Map<String, Object> point = points.get(i);
            String type = textOf(point, "type");
            if (type == null || !isKnownType(type)) {
                throw new IllegalStateException("DNP3 第 " + (i + 1)
                        + " 个点位 type 非法（binary/analog/counter）: " + type);
            }
            Integer index = intOf(point, "index");
            if (index == null || index < 0) {
                throw new IllegalStateException("DNP3 第 " + (i + 1) + " 个点位缺少合法 index");
            }
        }
    }

    /**
     * 单轮：读 Class 0 并按点位配置筛选投递；异常只计数。
     */
    void tickQuietly() {
        if (!running.get()) {
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-dnp3] 轮询失败: {}", describe(t));
        }
    }

    private void tick() throws Exception {
        tickCount.incrementAndGet();
        Dnp3Master current = master;
        if (current == null) {
            return;
        }
        List<Map<String, Object>> measured = current.readClass0();
        List<Map<String, Object>> rows = select(measured);
        if (rows.isEmpty()) {
            return;
        }
        receivedCount.addAndGet(rows.size());
        String pipelineId = resolvePipeline();
        DataHandler currentHandler = handler;
        if (pipelineId == null || currentHandler == null) {
            skippedCount.addAndGet(rows.size());
            return;
        }
        long now = System.currentTimeMillis();
        for (Map<String, Object> row : rows) {
            try {
                DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(row));
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(now);
                envelope.setTopics(Set.of("dnp3"));
                envelope.setTraceId("dnp3-" + (eventCount.get() + 1));
                envelope.addTrace("[DNP3] endpoint=" + host + ":" + port + " point=" + row.get("point"));
                currentHandler.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-dnp3] 行投递失败: {}", describe(t));
            }
        }
    }

    /**
     * 按点位配置筛选测量值：配置为空输出全部，否则只输出匹配项并套用配置名称。
     *
     * @param measured Class 0 读到的全部点
     * @return 投递行
     */
    List<Map<String, Object>> select(List<Map<String, Object>> measured) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (points.isEmpty()) {
            for (Map<String, Object> item : measured) {
                Map<String, Object> row = new LinkedHashMap<>(item);
                row.put("point", item.get("type") + "[" + item.get("index") + "]");
                row.put("_dnp3_endpoint", host + ":" + port);
                row.put("_dnp3_timestamp", System.currentTimeMillis());
                rows.add(row);
            }
            return rows;
        }
        for (Map<String, Object> point : points) {
            String type = normalizeType(textOf(point, "type"));
            int index = intOrDefault(point, "index", -1);
            for (Map<String, Object> item : measured) {
                if (!type.equals(normalizeType(String.valueOf(item.get("type"))))) {
                    continue;
                }
                if (!Integer.valueOf(index).equals(item.get("index"))) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>(item);
                String name = textOf(point, "name");
                row.put("point", name == null ? type + "[" + index + "]" : name);
                row.put("_dnp3_endpoint", host + ":" + port);
                row.put("_dnp3_timestamp", System.currentTimeMillis());
                rows.add(row);
                break;
            }
        }
        return rows;
    }

    /**
     * 构造连接配置。
     *
     * @return 连接配置
     */
    Dnp3Setting dnp3Setting() {
        return Dnp3Setting.of(host)
                .setPort(port)
                .setMasterAddress(masterAddress)
                .setOutstationAddress(outstationAddress)
                .setTimeout(timeout);
    }

    private String resolvePipeline() {
        String exact = sourceToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return sourceToPipeline.size() == 1 ? sourceToPipeline.values().iterator().next() : null;
    }

    private static boolean isKnownType(String type) {
        String normalized = normalizeType(type);
        return "binary".equals(normalized) || "analog".equals(normalized) || "counter".equals(normalized);
    }

    private static String normalizeType(String type) {
        if (type == null) {
            return "";
        }
        String normalized = type.trim().toLowerCase(Locale.ROOT);
        if ("binaryinput".equals(normalized) || "bi".equals(normalized)) {
            return "binary";
        }
        if ("analoginput".equals(normalized) || "ai".equals(normalized)) {
            return "analog";
        }
        return normalized;
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName() + (message == null ? "" : ": " + message);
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
