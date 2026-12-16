package com.chua.s7.support;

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
 * S7 主动采集器：按固定间隔短连接读取点位表（DB / M / I / Q）。
 *
 * <p>每轮新建连接（COTP 协商 + Setup + 若干 Read Var）后立刻关闭，不维护长连接：
 * 与 EtherNet/IP 采集器同口径，避免 PLC 侧连接配额被长期占用。点位配置：</p>
 *
 * <pre>{@code
 * {"type":"s7","kind":"active","sources":["s7-line1"],"config":{
 *   "host":"192.168.1.20","port":102,"rack":0,"slot":1,"interval":5000,
 *   "points":[
 *     {"name":"温度","db":1,"address":0,"length":2,"type":"int"},
 *     {"name":"产量","db":1,"address":2,"length":4,"type":"dint"},
 *     {"name":"M10","area":"M","address":10,"length":1,"type":"byte"}
 *   ]}}
 * }</pre>
 *
 * <p>点位字段：{@code name}（行标识，缺省 {@code p<n>}）、{@code area}（{@code DB}/{@code M}/{@code I}/{@code Q}，
 * 缺省 DB）、{@code db}（DB 号，非 DB 区忽略）、{@code address}（起始字节）、{@code length}（1~200 字节）、
 * {@code type}（{@code byte}/{@code word}/{@code int}/{@code dint}/{@code real}，缺省 word）。</p>
 *
 * <p>单点失败只计失败并继续其它点；整轮连不上才计一次轮询失败。S7 设备即从站，协议没有
 * 「设备写我方」的标准服务端，因此本模块<b>不提供被动采集器</b>。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("s7")
public class S7ActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "S7";

    /**
     * 缺省轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 5_000L;

    private volatile String host = "127.0.0.1";

    private volatile int port = S7Setting.DEFAULT_PORT;

    private volatile int rack = S7Setting.DEFAULT_RACK;

    private volatile int slot = S7Setting.DEFAULT_SLOT;

    private volatile int timeout = S7Setting.DEFAULT_TIMEOUT;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String source = "s7";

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
        value = intOf(config, "rack");
        if (value != null) {
            rack = value;
        }
        value = intOf(config, "slot");
        if (value != null) {
            slot = value;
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
        running.set(true);
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "datalake-s7-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-s7] 已启动: {}:{} (rack={}, slot={}), points={}, interval={}ms, source={}",
                host, port, rack, slot, points.size(), intervalMillis, source);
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
        log.info("[datalake-s7] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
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
        status.put("rack", rack);
        status.put("slot", slot);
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
     * 校验配置：至少一个点位，点位必须有地址与合法长度。
     */
    void validateConfig() {
        if (blank(host)) {
            throw new IllegalStateException("S7 采集器缺少 host 配置");
        }
        if (points.isEmpty()) {
            throw new IllegalStateException("S7 采集器至少需要一个点位（points）");
        }
        for (int i = 0; i < points.size(); i++) {
            Map<String, Object> point = points.get(i);
            Integer address = intOf(point, "address");
            if (address == null || address < 0) {
                throw new IllegalStateException("S7 第 " + (i + 1) + " 个点位缺少合法 address");
            }
            Integer length = intOf(point, "length");
            if (length != null && (length < 1 || length > 200)) {
                throw new IllegalStateException("S7 第 " + (i + 1) + " 个点位 length 非法（1~200）: " + length);
            }
        }
    }

    /**
     * 单轮：短连接读取全部点位并投递；异常只计数。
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
            log.warn("[datalake-s7] 轮询失败: {}", t.getMessage());
        }
    }

    private void tick() throws Exception {
        tickCount.incrementAndGet();
        S7Setting setting = S7Setting.of(host).setPort(port).setRack(rack).setSlot(slot).setTimeout(timeout);
        List<Map<String, Object>> rows = new ArrayList<>(points.size());
        int pointFailures = 0;
        try (S7Client client = new S7Client(setting)) {
            client.connect();
            for (int i = 0; i < points.size(); i++) {
                Map<String, Object> point = points.get(i);
                try {
                    rows.add(readPoint(client, point, i));
                } catch (Exception e) {
                    pointFailures++;
                    lastError = "point[" + i + "]: " + e.getMessage();
                    log.warn("[datalake-s7] 点位读取失败 {}: {}", pointName(point, i), e.getMessage());
                }
            }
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
                envelope.setTopics(Set.of("s7"));
                envelope.setTraceId("s7-" + (eventCount.get() + 1));
                envelope.addTrace("[S7] source=" + source + " point=" + row.get("point"));
                current.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-s7] 行投递失败: {}", t.getMessage());
            }
        }
    }

    /**
     * 读取一个点位并编码成行。
     *
     * @param client 已连接客户端
     * @param point  点位配置
     * @param index  下标（缺省名用）
     * @return 行
     * @throws Exception 读失败
     */
    private Map<String, Object> readPoint(S7Client client, Map<String, Object> point, int index) throws Exception {
        int area = areaOf(textOf(point, "area"));
        int db = intOrDefault(point, "db", 1);
        int address = intOrDefault(point, "address", 0);
        int length = intOrDefault(point, "length", 2);
        byte[] data = client.readArea(area, db, address, length);
        String type = textOf(point, "type");
        String decodeType = type == null ? "word" : type.toLowerCase(Locale.ROOT);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("point", pointName(point, index));
        row.put("area", areaName(area));
        row.put("db", db);
        row.put("address", address);
        row.put("length", length);
        row.put("type", decodeType);
        row.put("raw", hex(data));
        row.put("value", decode(data, decodeType));
        row.put("_s7_host", host);
        row.put("_s7_rack", rack);
        row.put("_s7_slot", slot);
        row.put("_s7_timestamp", System.currentTimeMillis());
        return row;
    }

    /**
     * 按类型解码（大端，S7 网络字节序）。
     *
     * @param data 原始字节
     * @param type 类型
     * @return 解码值
     */
    static Object decode(byte[] data, String type) {
        return switch (type) {
            case "byte" -> data.length >= 1 ? data[0] & 0xFF : null;
            case "int" -> data.length >= 2 ? (short) (((data[0] & 0xFF) << 8) | (data[1] & 0xFF)) : null;
            case "dint" -> data.length >= 4
                    ? ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF)
                    : null;
            case "real" -> data.length >= 4
                    ? Float.intBitsToFloat(((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16)
                    | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF))
                    : null;
            case "word" -> data.length >= 2 ? ((data[0] & 0xFF) << 8) | (data[1] & 0xFF) : null;
            default -> null;
        };
    }

    private String resolvePipeline() {
        String exact = sourceToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return sourceToPipeline.size() == 1 ? sourceToPipeline.values().iterator().next() : null;
    }

    private static int areaOf(String name) {
        if (name == null || name.isBlank()) {
            return S7Client.AREA_DB;
        }
        return switch (name.trim().toUpperCase(Locale.ROOT)) {
            case "M", "MK", "FLAG" -> S7Client.AREA_MK;
            case "I", "E", "INPUT", "PE" -> S7Client.AREA_PE;
            case "Q", "A", "OUTPUT", "PA" -> S7Client.AREA_PA;
            default -> S7Client.AREA_DB;
        };
    }

    private static String areaName(int area) {
        return switch (area) {
            case S7Client.AREA_MK -> "M";
            case S7Client.AREA_PE -> "I";
            case S7Client.AREA_PA -> "Q";
            default -> "DB";
        };
    }

    private static String pointName(Map<String, Object> point, int index) {
        String name = textOf(point, "name");
        return name == null ? "p" + (index + 1) : name;
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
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
