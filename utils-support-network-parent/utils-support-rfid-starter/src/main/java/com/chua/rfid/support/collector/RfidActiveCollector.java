package com.chua.rfid.support.collector;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.rfid.support.RfidBand;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.RfidReader;
import com.chua.rfid.support.RfidSetting;
import com.chua.rfid.support.model.RfidReadRequest;
import com.chua.rfid.support.model.RfidTag;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashSet;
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
import java.util.concurrent.atomic.AtomicLong;

/**
 * RFID 主动采集器：按固定间隔盘存并把标签行投递到数据湖管线。
 *
 * <p>读写走本模块 {@link RfidReader} 门面（TCP/串口双通道、频段编解码在门面内），
 * 本类只负责调度、行拼装与投递，不重复实现空口协议。配置经 {@link #configure(Map)}
 * 注入：{@code transport/host/port/portName/baudRate/band/power/antennaMask/
 * includeTid/dedupe/readTimeout/interval/source}。</p>
 *
 * <p>每条标签产出一行信封（{@code _rfid_epc/_rfid_band/_rfid_antenna} 元信息 +
 * 标签字段展开），{@code dedupe=true} 时跨轮未再读到的标签不再重复投递
 * （只投「新见或读数变化」的行），单轮异常只计数不打断调度。</p>
 *
 * <pre>{@code
 * {"type":"rfid","kind":"active","sources":["gate-1"],"config":{
 *   "transport":"tcp","host":"192.168.1.10","port":4001,"band":"UHF_EPC_GEN2",
 *   "includeTid":true,"dedupe":false,"interval":1000}}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("rfid")
public class RfidActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "RFID";

    /**
     * 默认轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 1_000L;

    private volatile String transportName = "tcp";

    private volatile String host = "127.0.0.1";

    private volatile int port = RfidSetting.DEFAULT_TCP_PORT;

    private volatile String portName;

    private volatile int baudRate = RfidSetting.DEFAULT_BAUD_RATE;

    private volatile String bandName = RfidBand.UHF_EPC_GEN2.name();

    private volatile int power;

    private volatile int antennaMask;

    private volatile boolean includeTid;

    private volatile boolean dedupe;

    private volatile int readTimeout = RfidSetting.DEFAULT_READ_TIMEOUT;

    private volatile int retries;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String source = "rfid";

    private volatile DataHandler handler;

    private volatile RfidReader reader;

    private volatile ScheduledExecutorService scheduler;

    private volatile boolean running;

    private final Map<String, String> topicToPipeline = new ConcurrentHashMap<>();

    private final Set<String> subscribedTopics = new CopyOnWriteArraySet<>();

    /**
     * 已投递过的标签签名（epc|tid|rssi|ant），dedupe 时跨轮去重。
     */
    private final Set<String> seen = java.util.Collections.synchronizedSet(new HashSet<>());

    private final AtomicLong tickCount = new AtomicLong();

    private final AtomicLong receivedCount = new AtomicLong();

    private final AtomicLong eventCount = new AtomicLong();

    private final AtomicLong failureCount = new AtomicLong();

    private final AtomicLong skippedCount = new AtomicLong();

    private volatile String lastError;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public RfidActiveCollector() {
    }

    /**
     * 按配置表设置参数（对应 {@code DlServiceDefinition.CollectorSpec#config}）。
     *
     * @param config 配置表，可为 null
     */
    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = text(config, "transport");
        if (text != null) {
            transportName = text.trim().toLowerCase(Locale.ROOT);
        }
        text = text(config, "host");
        if (text != null) {
            host = text;
        }
        Integer num = integer(config, "port");
        if (num != null && num > 0) {
            port = num;
        }
        text = text(config, "portName");
        if (text == null) {
            text = text(config, "port_name");
        }
        if (text != null) {
            portName = text;
        }
        num = integer(config, "baudRate");
        if (num != null && num > 0) {
            baudRate = num;
        }
        text = text(config, "band");
        if (text != null) {
            bandName = text;
        }
        num = integer(config, "power");
        if (num != null) {
            power = num;
        }
        num = integer(config, "antennaMask");
        if (num != null) {
            antennaMask = num;
        }
        Boolean flag = bool(config, "includeTid");
        if (flag != null) {
            includeTid = flag;
        }
        flag = bool(config, "dedupe");
        if (flag != null) {
            dedupe = flag;
        }
        num = integer(config, "readTimeout");
        if (num != null && num > 0) {
            readTimeout = num;
        }
        num = integer(config, "retries");
        if (num != null && num >= 0) {
            retries = num;
        }
        Long millis = longValue(config, "interval");
        if (millis == null) {
            millis = longValue(config, "intervalMillis");
        }
        if (millis != null && millis > 0) {
            intervalMillis = millis;
        }
        text = text(config, "source");
        if (text != null) {
            source = text;
        }
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return port;
    }

    @Override
    public void start(int port) {
        if (running) {
            return;
        }
        RfidReader created = createReader();
        created.connect();
        reader = created;
        running = true;
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "datalake-rfid-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-rfid] 已启动: endpoint={}, band={}, includeTid={}, interval={}ms",
                describeEndpoint(), bandName, includeTid, intervalMillis);
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService current = scheduler;
        scheduler = null;
        if (current != null) {
            current.shutdownNow();
        }
        RfidReader currentReader = reader;
        reader = null;
        if (currentReader != null) {
            try {
                currentReader.close();
            } catch (Throwable ignored) {
                // 关闭失败只影响连接回收，不打断停止流程
            }
        }
        log.info("[datalake-rfid] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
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
        status.put("protocol", PROTOCOL);
        status.put("running", running);
        status.put("endpoint", describeEndpoint());
        status.put("band", bandName);
        status.put("includeTid", includeTid);
        status.put("dedupe", dedupe);
        status.put("seenCount", (long) seen.size());
        status.put("intervalMillis", intervalMillis);
        status.put("mappings", Map.copyOf(topicToPipeline));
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
     * 经门面按传输方式创建读写器。
     *
     * @return 读写器实例（尚未 connect）
     */
    private RfidReader createReader() {
        RfidBand band = RfidBand.fromName(bandName);
        if (band == null) {
            throw new IllegalStateException("RFID 频段名非法: " + bandName);
        }
        RfidSetting setting = RfidSetting.defaults()
                .setBand(band)
                .setPower(power)
                .setAntennaMask(antennaMask)
                .setReadTimeout(readTimeout)
                .setRetries(retries);
        String normalized = transportName == null ? "tcp" : transportName.trim().toLowerCase(Locale.ROOT);
        if ("serial".equals(normalized) || "rs485".equals(normalized) || "rs232".equals(normalized)) {
            if (portName == null || portName.isBlank()) {
                throw new IllegalStateException("RFID 串口采集缺少 portName 配置");
            }
            setting.setTransport(com.chua.rfid.support.RfidTransport.SERIAL)
                    .setPortName(portName)
                    .setBaudRate(baudRate);
        } else {
            setting.setTransport(com.chua.rfid.support.RfidTransport.TCP)
                    .setHost(host)
                    .setPort(port);
        }
        try {
            RfidReader created = RfidReader.create(setting);
            if (created == null) {
                throw new IllegalStateException("未找到 RFID 读写器实现: " + normalized);
            }
            return created;
        } catch (RfidException e) {
            throw new IllegalStateException("RFID 读写器创建失败: " + e.getMessage(), e);
        }
    }

    private String describeEndpoint() {
        String normalized = transportName == null ? "tcp" : transportName.trim().toLowerCase(Locale.ROOT);
        if ("serial".equals(normalized) || "rs485".equals(normalized) || "rs232".equals(normalized)) {
            return "serial://" + portName + "@" + baudRate;
        }
        return "tcp://" + host + ":" + port;
    }

    /**
     * 单轮轮询：异常不外抛，避免打断调度。
     */
    private void tickQuietly() {
        if (!running) {
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-rfid] 轮询失败: {}", t.getMessage());
        }
    }

    /**
     * 一轮：盘存并逐标签投递，单行失败只计数。
     */
    private void tick() {
        tickCount.incrementAndGet();
        RfidReader current = reader;
        if (current == null) {
            skippedCount.incrementAndGet();
            return;
        }
        String pipelineId = resolvePipeline();
        RfidBand band = RfidBand.fromName(bandName);
        RfidReadRequest request = RfidReadRequest.inventoryOnly(band, includeTid);
        List<RfidTag> tags = current.inventory(request);
        if (tags == null || tags.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (RfidTag tag : tags) {
            if (tag == null || tag.epc() == null) {
                continue;
            }
            receivedCount.incrementAndGet();
            if (dedupe && !seen.add(signature(tag))) {
                continue;
            }
            if (pipelineId == null || handler == null) {
                skippedCount.incrementAndGet();
                continue;
            }
            try {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("_rfid_epc", tag.epc());
                row.put("_rfid_band", band == null ? bandName : band.name());
                row.put("_rfid_antenna", tag.antennaId());
                row.putAll(tag.toRow());
                DataEnvelope envelope = new DataEnvelope(row);
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(now);
                envelope.setTopics(Set.of("rfid"));
                envelope.setTraceId("rfid-" + (eventCount.get() + 1));
                envelope.addTrace("[RFID] source=" + source + ", epc=" + tag.epc());
                handler.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-rfid] 行投递失败: {}", t.getMessage());
            }
        }
    }

    /**
     * 标签签名（dedupe 用）：epc+tid+rssi+天线，读数变化即视为新行。
     *
     * @param tag 标签
     * @return 签名
     */
    static String signature(RfidTag tag) {
        return tag.epc() + "|" + (tag.tid() == null ? "" : tag.tid())
                + "|" + (tag.rssiDbm() == null ? "" : tag.rssiDbm())
                + "|" + (tag.antennaId() == null ? "" : tag.antennaId());
    }

    /**
     * 解析源对应的管线：先精确匹配 source，再退化为唯一映射。
     *
     * @return 管线标识，未绑定返回 null
     */
    private String resolvePipeline() {
        String exact = topicToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return topicToPipeline.size() == 1 ? topicToPipeline.values().iterator().next() : null;
    }

    private static String text(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Boolean bool(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static Integer integer(Map<String, Object> config, String key) {
        Long value = longValue(config, key);
        return value == null ? null : value.intValue();
    }

    private static Long longValue(Map<String, Object> config, String key) {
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
