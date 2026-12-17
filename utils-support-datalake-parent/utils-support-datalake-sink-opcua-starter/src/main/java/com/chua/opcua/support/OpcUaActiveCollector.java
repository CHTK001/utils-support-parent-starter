package com.chua.opcua.support;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;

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
 * OPC UA 主动采集器：按固定间隔短连接读取节点 Value 属性。
 *
 * <p>每轮新建会话、批量读一次、立即关闭——与其它工业协议采集器同口径，
 * 避免长期占用设备的会话配额（OPC UA 服务端通常有会话/订阅上限）。点位配置：</p>
 *
 * <pre>{@code
 * {"type":"opcua","kind":"active","sources":["opcua-line1"],"config":{
 *   "endpoint":"opc.tcp://192.168.1.30:4840","interval":5000,
 *   "username":"operator","password":"secret",
 *   "points":[
 *     {"name":"温度","nodeId":"ns=2;s=Line1.Temp"},
 *     {"name":"产量","nodeId":"ns=2;i=1001"}
 *   ]}}
 * }</pre>
 *
 * <p>点位字段：{@code name}（行标识，缺省 {@code p<n>}）、{@code nodeId}
 * （{@code ns=<索引>;s=<字符串>} 或 {@code ns=<索引>;i=<数字>}，必填）。
 * 用户名口令可省略（匿名）；端点必须是 {@code opc.tcp://}。</p>
 *
 * <p>单点 Bad 状态码只记入该行（{@code status}/{@code statusCode} 字段），不算通信失败；
 * 整轮连不上或读请求失败才计一次轮询失败。被动侧（本进程作为 OPC UA 服务端接受写入/订阅）
 * 未实现：服务端需要证书、地址空间与订阅管理，属独立能力，不在本模块内伪造。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("opcua")
public class OpcUaActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "OPC_UA";

    /**
     * 缺省轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 5_000L;

    private volatile String endpoint = "opc.tcp://127.0.0.1:4840";

    private volatile int timeout = OpcUaSetting.DEFAULT_TIMEOUT;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String username;

    private volatile String password;

    private volatile String source = "opcua";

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
        return 4840;
    }

    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = textOf(config, "endpoint");
        if (text == null) {
            text = textOf(config, "url");
        }
        if (text != null) {
            endpoint = text;
        }
        Integer value = intOf(config, "timeout");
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
        text = textOf(config, "username");
        if (text != null) {
            username = text;
        }
        Object secret = config.get("password");
        if (secret != null) {
            password = String.valueOf(secret);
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
            Thread thread = new Thread(runnable, "datalake-opcua-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-opcua] 已启动: endpoint={}, points={}, interval={}ms, source={}",
                endpoint, points.size(), intervalMillis, source);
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
        log.info("[datalake-opcua] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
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
        status.put("endpoint", endpoint);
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
     * 校验配置：端点合法、至少一个点位、每个点位有 nodeId。
     */
    void validateConfig() {
        if (blank(endpoint) || !endpoint.trim().startsWith("opc.tcp://")) {
            throw new IllegalStateException("OPC UA 采集器缺少合法 endpoint（必须以 opc.tcp:// 开头）");
        }
        if (points.isEmpty()) {
            throw new IllegalStateException("OPC UA 采集器至少需要一个点位（points）");
        }
        for (int i = 0; i < points.size(); i++) {
            String nodeId = textOf(points.get(i), "nodeId");
            if (nodeId == null) {
                throw new IllegalStateException("OPC UA 第 " + (i + 1) + " 个点位缺少 nodeId");
            }
            try {
                NodeId.parse(nodeId);
            } catch (RuntimeException e) {
                throw new IllegalStateException("OPC UA 第 " + (i + 1)
                        + " 个点位 nodeId 非法: " + nodeId, e);
            }
        }
    }

    /**
     * 单轮：短会话读取全部点位并投递；异常只计数。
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
            log.warn("[datalake-opcua] 轮询失败: {}", t.getMessage());
        }
    }

    private void tick() throws Exception {
        tickCount.incrementAndGet();
        OpcUaSetting setting = new OpcUaSetting()
                .setEndpoint(endpoint)
                .setTimeout(timeout)
                .setUsername(username)
                .setPassword(password);
        List<NodeId> nodeIds = new ArrayList<>(points.size());
        for (Map<String, Object> point : points) {
            nodeIds.add(NodeId.parse(textOf(point, "nodeId")));
        }
        List<DataValue> values;
        try (OpcUaClient client = new OpcUaClient(setting)) {
            client.connect();
            values = client.readValues(nodeIds);
        }
        List<Map<String, Object>> rows = new ArrayList<>(points.size());
        int pointFailures = 0;
        for (int i = 0; i < points.size(); i++) {
            Map<String, Object> point = points.get(i);
            DataValue dataValue = i < values.size() ? values.get(i) : null;
            if (dataValue == null) {
                pointFailures++;
                lastError = "point[" + i + "]: 响应缺少该点位";
                log.warn("[datalake-opcua] 响应缺少点位 {}", pointName(point, i));
                continue;
            }
            rows.add(toRow(point, dataValue, i));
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
                envelope.setTopics(Set.of("opcua"));
                envelope.setTraceId("opcua-" + (eventCount.get() + 1));
                envelope.addTrace("[OPCUA] endpoint=" + endpoint + " node=" + row.get("nodeId"));
                current.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-opcua] 行投递失败: {}", t.getMessage());
            }
        }
    }

    /**
     * 把一个点位的数据值编码成行（Bad 状态码保留在行内，不抛异常）。
     *
     * @param point     点位配置
     * @param dataValue 数据值
     * @param index     下标（缺省名用）
     * @return 行
     */
    static Map<String, Object> toRow(Map<String, Object> point, DataValue dataValue, int index) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("point", pointName(point, index));
        row.put("nodeId", String.valueOf(point.get("nodeId")));
        row.put("statusCode", dataValue.getStatusCode() == null ? null : dataValue.getStatusCode().getValue());
        row.put("status", statusName(dataValue));
        row.put("value", dataValue.getValue() == null ? null : normalize(dataValue.getValue().getValue()));
        row.put("sourceTime", dataValue.getSourceTime() == null ? null : dataValue.getSourceTime().getUtcTime());
        row.put("serverTime", dataValue.getServerTime() == null ? null : dataValue.getServerTime().getUtcTime());
        row.put("_opcua_timestamp", System.currentTimeMillis());
        return row;
    }

    /**
     * 把 Milo 的 Variant 值转成可序列化形式（unsigned 数字、数组与 ByteString 等）。
     *
     * @param value 原值
     * @return 可序列化值
     */
    static Object normalize(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number
                || value instanceof String
                || value instanceof Boolean
                || value instanceof Map<?, ?>) {
            return value;
        }
        if (value instanceof Object[] array) {
            List<Object> list = new ArrayList<>(array.length);
            for (Object item : array) {
                list.add(normalize(item));
            }
            return list;
        }
        return String.valueOf(value);
    }

    private static String statusName(DataValue dataValue) {
        if (dataValue == null || dataValue.getStatusCode() == null) {
            return "UNKNOWN";
        }
        if (dataValue.getStatusCode().isGood()) {
            return "GOOD";
        }
        return dataValue.getStatusCode().isUncertain() ? "UNCERTAIN" : "BAD";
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
