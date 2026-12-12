package com.chua.mqtt.support.collector;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.datalake.support.spi.collection.PassiveCollector;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttCallback;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.MqttDisconnectResponse;
import org.eclipse.paho.mqttv5.client.IMqttToken;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.eclipse.paho.mqttv5.common.MqttMessage;
import org.eclipse.paho.mqttv5.common.packet.MqttProperties;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MQTT 5 被动采集器：订阅 Broker，把消息归一化成 {@link DataEnvelope} 交给管线。
 *
 * <p>取代原 {@code datalake-mqtt-starter} 的 {@code MqttInboundAdapter}：
 * 采集器以 {@link PassiveCollector} SPI 注册（名称 {@code mqtt-v5}），
 * 由数据中台的 {@code CollectorManager} 统一发现、启动、停止与绑定管线。</p>
 *
 * <p>消息体处理：以 {@code {} 开头的文本按 JSON 对象解析；数组/标量/非 JSON
 * 文本包成 {@code {"payload": 原文}}；额外注入 {@code _mqtt_topic} /
 * {@code _mqtt_qos} / {@code _mqtt_retained}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("mqtt-v5")
public class MqttV5PassiveCollector implements PassiveCollector,
        com.chua.datalake.support.spi.collection.ConfigurableCollector {

    /**
     * JSON 解析器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 连接配置。
     */
    private volatile MqttCollectorConfig config;

    /**
     * Paho 客户端。
     */
    private volatile MqttClient client;

    /**
     * 数据处理器。
     */
    private volatile DataHandler handler;

    /**
     * 源（topic）→ 管线。
     */
    private final Map<String, String> mappings = new ConcurrentHashMap<>();

    /**
     * 已订阅主题。
     */
    private final Set<String> topics = new CopyOnWriteArraySet<>();

    /**
     * 运行状态。
     */
    private volatile boolean running;

    /**
     * 事件计数。
     */
    private final AtomicLong eventCount = new AtomicLong();

    /**
     * 失败计数。
     */
    private final AtomicLong failureCount = new AtomicLong();

    /**
     * 最近交付时间（纳秒，drain 判定用）。
     */
    private volatile long lastDeliverNanos = System.nanoTime();

    /**
     * 构造采集器。
     *
     * @param config 连接配置
     */
    public MqttV5PassiveCollector(MqttCollectorConfig config) {
        this.config = config;
    }

    /**
     * 无参构造（SPI 反射实例化用），连接参数经 {@link #configure(Map)} 注入。
     */
    public MqttV5PassiveCollector() {
        this.config = null;
    }

    /**
     * 按配置表设置连接参数（对应服务定义的采集器 config）。
     *
     * <p>支持 brokerUrl（或 broker）/ clientId / topic（或 topics，取首项）/ qos /
     * username（或 user）/ password。topic 缺省回落已注册映射的第一个源。</p>
     *
     * @param values 配置表，可为 null
     */
    @Override
    public void configure(Map<String, Object> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        String broker = text(values, "brokerUrl");
        if (broker == null) {
            broker = text(values, "broker");
        }
        String clientId = text(values, "clientId");
        String topic = text(values, "topic");
        if (topic == null) {
            Object topics = values.get("topics");
            if (topics instanceof java.util.Collection<?> collection && !collection.isEmpty()) {
                topic = String.valueOf(collection.iterator().next());
            } else if (topics != null && !String.valueOf(topics).isBlank()) {
                topic = String.valueOf(topics);
            }
        }
        Integer qos = integer(values, "qos");
        String username = text(values, "username");
        if (username == null) {
            username = text(values, "user");
        }
        String password = text(values, "password");
        MqttCollectorConfig current = config;
        this.config = new MqttCollectorConfig(
                broker != null ? broker : (current == null ? null : current.brokerUrl()),
                clientId != null ? clientId : (current == null ? null : current.clientId()),
                topic != null ? topic : (current == null ? null : current.topic()),
                qos != null ? qos : (current == null ? 1 : current.qos()),
                username != null ? username : (current == null ? null : current.username()),
                password != null ? password : (current == null ? null : current.password()));
    }

    private static String text(Map<String, Object> values, String key) {
        Object value = values == null ? null : values.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Integer integer(Map<String, Object> values, String key) {
        Object value = values == null ? null : values.get(key);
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

    @Override
    public String protocol() {
        return "MQTT-V5";
    }

    @Override
    public boolean supports(String databaseProduct) {
        return false;
    }

    @Override
    public void start() throws Exception {
        if (running) {
            return;
        }
        if (handler == null) {
            throw new IllegalStateException("未注入 DataHandler，无法启动 MQTT 采集器");
        }
        if (config == null || config.topic() == null || config.topic().isBlank()) {
            throw new IllegalStateException("缺少 MQTT 订阅主题");
        }
        MqttClient created = new MqttClient(config.brokerUrl(), config.clientId(), new MemoryPersistence());
        MqttConnectionOptions options = new MqttConnectionOptions();
        options.setCleanStart(true);
        options.setKeepAliveInterval(30);
        options.setAutomaticReconnect(true);
        if (config.username() != null) {
            options.setUserName(config.username());
        }
        if (config.password() != null) {
            options.setPassword(config.password().getBytes(StandardCharsets.UTF_8));
        }
        created.setCallback(new Callback());
        try {
            created.connect(options);
            created.subscribe(config.topic(), config.qos());
        } catch (MqttException e) {
            release(created);
            throw new IllegalStateException("[mqtt-v5] 启动失败: broker=" + config.brokerUrl()
                    + ", topic=" + config.topic() + " — " + e.getMessage(), e);
        }
        this.client = created;
        this.running = true;
        log.info("[mqtt-v5] 已启动: broker={}, topic={}, qos={}",
                config.brokerUrl(), config.topic(), config.qos());
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }
        drain(1000L);
        running = false;
        MqttClient current = client;
        client = null;
        release(current);
        log.info("[mqtt-v5] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
    }

    /**
     * 释放 Paho 客户端。
     *
     * @param current 客户端
     */
    private static void release(MqttClient current) {
        if (current == null) {
            return;
        }
        try {
            if (current.isConnected()) {
                current.disconnect();
            }
        } catch (MqttException e) {
            log.debug("[mqtt-v5] 断开异常: {}", e.getMessage());
        }
        try {
            current.close();
        } catch (MqttException e) {
            log.debug("[mqtt-v5] 关闭异常: {}", e.getMessage());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerMapping(String source, String pipelineId) {
        if (source == null || source.isBlank() || pipelineId == null || pipelineId.isBlank()) {
            return;
        }
        mappings.put(source, pipelineId);
        topics.add(source);
    }

    @Override
    public void unregisterMapping(String source) {
        if (source != null) {
            mappings.remove(source);
            topics.remove(source);
        }
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(mappings);
    }

    @Override
    public Set<String> subscribedSources() {
        return Set.copyOf(topics);
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", protocol());
        status.put("running", running);
        status.put("mappings", mappings.size());
        status.put("sources", topics);
        status.put("eventCount", eventCount.get());
        status.put("failureCount", failureCount.get());
        return status;
    }

    @Override
    public boolean drain(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (System.nanoTime() - lastDeliverNanos >= 300_000_000L) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * 解析来源 topic 对应的管线。
     *
     * @param topic 主题
     * @return 管线；未配置返回 null
     */
    private String resolvePipeline(String topic) {
        String exact = mappings.get(topic);
        if (exact != null) {
            return exact;
        }
        String wildcard = mappings.get("#");
        if (wildcard != null) {
            return wildcard;
        }
        return mappings.size() == 1 ? mappings.values().iterator().next() : null;
    }

    /**
     * Paho 回调。
     */
    private final class Callback implements MqttCallback {

        @Override
        public void disconnected(MqttDisconnectResponse response) {
            log.warn("[mqtt-v5] 连接断开: {}", response == null ? null : response.getReasonString());
        }

        @Override
        public void mqttErrorOccurred(MqttException exception) {
            failureCount.incrementAndGet();
            log.error("[mqtt-v5] MQTT 错误: {}", exception.getMessage(), exception);
        }

        @Override
        public void messageArrived(String topic, MqttMessage message) {
            try {
                String pipelineId = resolvePipeline(topic);
                if (pipelineId == null) {
                    log.debug("[mqtt-v5] 未配置的 topic，跳过: {}", topic);
                    return;
                }
                Map<String, Object> data = toMap(new String(message.getPayload(), StandardCharsets.UTF_8));
                data.put("_mqtt_topic", topic);
                data.put("_mqtt_qos", message.getQos());
                data.put("_mqtt_retained", message.isRetained());
                DataEnvelope envelope = new DataEnvelope(data);
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(System.currentTimeMillis());
                envelope.setTopics(Set.of("mqtt"));
                envelope.setTraceId("mqtt-" + eventCount.incrementAndGet());
                envelope.addTrace("[MQTT] topic=" + topic + " qos=" + message.getQos());
                handler.handle(pipelineId, envelope);
                lastDeliverNanos = System.nanoTime();
            } catch (Exception e) {
                failureCount.incrementAndGet();
                log.error("[mqtt-v5] 消息处理失败: topic={}, {}", topic, e.getMessage(), e);
            }
        }

        @Override
        public void deliveryComplete(IMqttToken token) {
        }

        @Override
        public void connectComplete(boolean reconnect, String serverURI) {
            log.info("[mqtt-v5] {}连接成功: {}", reconnect ? "重新" : "", serverURI);
        }

        @Override
        public void authPacketArrived(int reasonCode, MqttProperties properties) {
        }
    }

    /**
     * 消息体转行数据。
     *
     * @param payload 文本
     * @return 行数据
     * @throws Exception JSON 解析失败
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(String payload) throws Exception {
        String trimmed = payload == null ? "" : payload.trim();
        if (trimmed.startsWith("{")) {
            return MAPPER.readValue(trimmed, Map.class);
        }
        Map<String, Object> wrapped = Wraps.linkedMap();
        wrapped.put("payload", payload);
        return wrapped;
    }
}
