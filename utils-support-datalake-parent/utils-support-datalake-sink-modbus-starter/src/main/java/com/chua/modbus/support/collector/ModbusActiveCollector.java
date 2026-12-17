package com.chua.modbus.support.collector;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.modbus.support.ModbusClient;
import com.chua.modbus.support.ModbusProtocol;
import com.chua.modbus.support.ModbusSetting;
import com.chua.modbus.support.ModbusException;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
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
 * Modbus 主动采集器：按固定间隔从从站轮询四区数据，交付给管线。
 *
 * <p>协议读写走本模块 {@link ModbusClient} SPI（TCP/UDP/RTU/ASCII），
 * 本类只负责调度、行拼装与投递，不重复实现 Modbus 协议。配置经 {@link #configure(Map)}
 * 注入，支持部分脚本配置：既可给结构化配置（host/port/protocol/unitId/areas），
 * 也可给 {@code script} 路径由 Groovy 脚本返回上述配置 Map（二选一，结构化优先）。
 * 脚本只在 {@link #start(int)} 时执行一次得到配置，不按轮执行。</p>
 *
 * <p>四区全做：holding（保持寄存器，03）、input（输入寄存器，04）、
 * coil（线圈，01）、discrete（离散输入，02）。每区一条配置项
 * {@code {area, address, quantity, decode?}}；寄存器区支持 {@code decode} 解码
 * （int/float32/float64/uint32 等，含字节序后缀），位区恒为布尔值。</p>
 *
 * <p>每轮每个区产出一行信封（区字段展开 + {@code _modbus_area/unit/address} 元信息），
 * 单区失败只计 failureCount、不中断其它区，整轮无区成功也只留痕。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("modbus")
public class ModbusActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "MODBUS";

    /**
     * 默认轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 5_000L;

    /**
     * 默认从站地址。
     */
    public static final int DEFAULT_UNIT_ID = 1;

    /**
     * 默认读超时（毫秒）。
     */
    public static final int DEFAULT_READ_TIMEOUT = 3_000;

    private volatile String host = "127.0.0.1";

    private volatile int port = 502;

    private volatile String protocolName = "tcp";

    private volatile int unitId = DEFAULT_UNIT_ID;

    private volatile int readTimeout = DEFAULT_READ_TIMEOUT;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String source = "modbus";

    /**
     * 结构化区配置：每项含 area/address/quantity/decode（可选）。
     */
    private volatile List<Map<String, Object>> areas = new ArrayList<>();

    /**
     * 脚本配置路径（可选）：脚本返回配置 Map，与结构化配置二选一。
     */
    private volatile String scriptPath;

    private volatile String engine = "groovy";

    private volatile DataHandler handler;

    private volatile ModbusClient client;

    private volatile ScheduledExecutorService scheduler;

    private volatile boolean running;

    private final Map<String, String> topicToPipeline = new ConcurrentHashMap<>();

    private final Set<String> subscribedTopics = new CopyOnWriteArraySet<>();

    private final AtomicLong tickCount = new AtomicLong();

    private final AtomicLong receivedCount = new AtomicLong();

    private final AtomicLong eventCount = new AtomicLong();

    private final AtomicLong failureCount = new AtomicLong();

    private final AtomicLong skippedCount = new AtomicLong();

    private volatile String lastError;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public ModbusActiveCollector() {
    }

    /**
     * 按配置表设置参数（对应 {@code DlServiceDefinition.CollectorSpec#config}）。
     *
     * <p>支持 host/port/protocol/unitId/readTimeout/interval(或 intervalMillis)/source，
     * 以及 {@code areas}（区列表）与 {@code script}（脚本路径，二选一，结构化优先）。
     * 还支持一条区配置的平铺写法 {@code area/address/quantity/decode}。</p>
     *
     * @param config 配置表，可为 null
     */
    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = text(config, "host");
        if (text != null) {
            host = text;
        }
        Integer num = integer(config, "port");
        if (num != null && num > 0) {
            port = num;
        }
        text = text(config, "protocol");
        if (text != null) {
            protocolName = text.trim().toLowerCase(Locale.ROOT);
        }
        num = integer(config, "unitId");
        if (num == null) {
            num = integer(config, "slaveId");
        }
        if (num != null) {
            unitId = num;
        }
        num = integer(config, "readTimeout");
        if (num != null && num > 0) {
            readTimeout = num;
        }
        num = integer(config, "connectTimeout");
        if (num != null && num > 0) {
            readTimeout = num;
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
        text = text(config, "engine");
        if (text != null) {
            engine = text;
        }
        text = text(config, "script");
        if (text == null) {
            text = text(config, "scriptPath");
        }
        if (text != null) {
            scriptPath = text;
        }
        Object areasValue = config.get("areas");
        if (areasValue instanceof Collection<?> collection && !collection.isEmpty()) {
            areas = toAreaList(collection);
        } else if (config.containsKey("area")) {
            Map<String, Object> single = new LinkedHashMap<>();
            single.put("area", config.get("area"));
            single.put("address", config.get("address"));
            single.put("quantity", config.get("quantity"));
            if (config.get("decode") != null) {
                single.put("decode", config.get("decode"));
            }
            areas = List.of(single);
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
        applyScriptConfig();
        if (areas == null || areas.isEmpty()) {
            throw new IllegalStateException("Modbus 主动采集器缺少 areas 配置");
        }
        ModbusClient created = createClient();
        created.connect();
        client = created;
        running = true;
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "datalake-modbus-collector");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("[datalake-modbus] 已启动: target={}:{}, protocol={}, unitId={}, areas={}, interval={}ms",
                host, this.port, protocolName, unitId, areas.size(), intervalMillis);
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService current = scheduler;
        scheduler = null;
        if (current != null) {
            current.shutdownNow();
        }
        ModbusClient currentClient = client;
        client = null;
        if (currentClient != null) {
            try {
                currentClient.close();
            } catch (Throwable ignored) {
                // 关闭失败只影响连接回收，不打断停止流程
            }
        }
        log.info("[datalake-modbus] 已停止: events={}, failures={}", eventCount.get(), failureCount.get());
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
        status.put("host", host);
        status.put("port", port);
        status.put("transport", protocolName);
        status.put("unitId", unitId);
        status.put("intervalMillis", intervalMillis);
        status.put("areas", areas == null ? List.of() : List.copyOf(areas));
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
     * 执行脚本配置（仅提供 script 且没有结构化 areas 时）：脚本返回配置 Map。
     */
    private void applyScriptConfig() {
        if (scriptPath == null || scriptPath.isBlank()) {
            return;
        }
        if (areas != null && !areas.isEmpty()) {
            return;
        }
        try {
            Object result = openFlow(engine).execute(java.nio.file.Path.of(scriptPath),
                    Map.of("source", source));
            if (result instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> cfg = (Map<String, Object>) map;
                configure(cfg);
            }
        } catch (Throwable t) {
            log.warn("[datalake-modbus] 脚本配置执行失败: {}", t.getMessage());
        }
    }

    /**
     * 打开脚本引擎：按原样取名，失败再按小写重试（与脚本采集器同口径）。
     *
     * @param engineName 引擎名
     * @return 脚本流程
     */
    private static com.chua.common.support.task.script.ScriptFlow openFlow(String engineName) {
        try {
            return com.chua.common.support.task.script.ScriptFlow.of(engineName);
        } catch (RuntimeException original) {
            String lower = engineName == null ? null : engineName.trim().toLowerCase(Locale.ROOT);
            if (lower != null && !lower.equals(engineName)) {
                try {
                    return com.chua.common.support.task.script.ScriptFlow.of(lower);
                } catch (RuntimeException ignored) {
                    // 回落原始异常
                }
            }
            throw original;
        }
    }

    /**
     * 经 ModbusClient SPI 创建客户端。
     *
     * @return 客户端实例（尚未 connect）
     */
    private ModbusClient createClient() {
        ModbusProtocol protocol;
        try {
            protocol = ModbusProtocol.valueOf(protocolName.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Modbus 协议名非法: " + protocolName, e);
        }
        ModbusSetting setting = ModbusSetting.of(host, port)
                .setProtocol(protocol)
                .setUnitId(unitId)
                .setReadTimeout(readTimeout);
        if (protocol.isSerial()) {
            // 串口场景 host 字段作串口名兜底；正常配置请用 portName 配置项直接注入
            setting.setPortName(host);
        }
        try {
            return ModbusClient.create(setting);
        } catch (ModbusException e) {
            throw new IllegalStateException("Modbus 客户端创建失败: " + e.getMessage(), e);
        }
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
            log.warn("[datalake-modbus] 轮询失败: {}", t.getMessage());
        }
    }

    /**
     * 一轮：逐区读取并投递，单区失败只计数。
     */
    private void tick() {
        tickCount.incrementAndGet();
        String pipelineId = resolvePipeline();
        ModbusClient current = client;
        if (current == null) {
            skippedCount.incrementAndGet();
            return;
        }
        long now = System.currentTimeMillis();
        for (Map<String, Object> area : areas) {
            Map<String, Object> row;
            try {
                row = readArea(current, area);
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-modbus] 区读取失败: area={}, {}", area.get("area"), t.getMessage());
                continue;
            }
            if (row == null) {
                continue;
            }
            receivedCount.incrementAndGet();
            if (pipelineId == null || handler == null) {
                skippedCount.incrementAndGet();
                continue;
            }
            try {
                DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(row));
                envelope.setPipelineId(pipelineId);
                envelope.setTimestamp(now);
                envelope.setTopics(Set.of("modbus"));
                envelope.setTraceId("modbus-" + (eventCount.get() + 1));
                envelope.addTrace("[Modbus] source=" + source + ", area=" + row.get("_modbus_area"));
                handler.handle(pipelineId, envelope);
                eventCount.incrementAndGet();
            } catch (Throwable t) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-modbus] 行投递失败: {}", t.getMessage());
            }
        }
    }

    /**
     * 读取一个区并拼成行。
     *
     * @param current 客户端
     * @param area    区配置
     * @return 行数据；区名不合法返回 null
     */
    private Map<String, Object> readArea(ModbusClient current, Map<String, Object> area) {
        String areaName = text(area, "area");
        if (areaName == null) {
            return null;
        }
        String normalized = areaName.trim().toLowerCase(Locale.ROOT);
        int address = intValue(area, "address", 0);
        int quantity = intValue(area, "quantity", 1);
        if (quantity <= 0) {
            quantity = 1;
        }
        String decode = text(area, "decode");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("_modbus_area", normalized);
        row.put("_modbus_unit", unitId);
        row.put("_modbus_address", address);
        switch (normalized) {
            case "holding", "hold", "03" -> {
                int[] values = current.readHoldingRegisters(address, quantity);
                putRegisters(row, values, decode);
            }
            case "input", "04" -> {
                int[] values = current.readInputRegisters(address, quantity);
                putRegisters(row, values, decode);
            }
            case "coil", "coils", "01" -> {
                boolean[] values = current.readCoils(address, quantity);
                putBits(row, values);
            }
            case "discrete", "discretes", "02" -> {
                boolean[] values = current.readDiscreteInputs(address, quantity);
                putBits(row, values);
            }
            default -> {
                log.warn("[datalake-modbus] 未知区名，跳过: {}", areaName);
                return null;
            }
        }
        return row;
    }

    /**
     * 寄存器行写入：无解码时逐个 {@code r0..rN}；有解码时按类型拼值（不足长度跳过该值并留痕）。
     *
     * @param row    行
     * @param values 寄存器值
     * @param decode 解码名，可为 null
     */
    static void putRegisters(Map<String, Object> row, int[] values, String decode) {
        if (values == null) {
            return;
        }
        if (decode == null || decode.isBlank() || "int".equalsIgnoreCase(decode.trim())) {
            for (int i = 0; i < values.length; i++) {
                row.put("r" + i, values[i]);
            }
            return;
        }
        String kind = decode.trim().toLowerCase(Locale.ROOT);
        boolean swapped = false;
        if (kind.endsWith("-swap") || kind.endsWith("_swap")) {
            swapped = true;
            kind = kind.substring(0, kind.lastIndexOf('-') > 0 ? kind.lastIndexOf('-') : kind.lastIndexOf('_'));
        }
        int regsPer = switch (kind) {
            case "float32", "uint32", "int32" -> 2;
            case "float64", "uint64", "int64" -> 4;
            default -> 1;
        };
        for (int base = 0; base + regsPer <= values.length; base += regsPer) {
            Object decoded = decodeRegisters(values, base, regsPer, kind, swapped);
            if (decoded != null) {
                row.put("r" + (base / regsPer), decoded);
            }
        }
    }

    /**
     * 按解码类型合并寄存器。
     *
     * @param values   寄存器值
     * @param base     起始下标
     * @param regsPer  每值占用寄存器数
     * @param kind     解码名（小写）
     * @param swapped  是否交换字序
     * @return 解码值；类型不支持返回 null
     */
    static Object decodeRegisters(int[] values, int base, int regsPer, String kind, boolean swapped) {
        long raw = 0;
        if (swapped) {
            for (int i = base + regsPer - 1; i >= base; i--) {
                raw = (raw << 16) | (values[i] & 0xFFFFL);
            }
        } else {
            for (int i = base; i < base + regsPer; i++) {
                raw = (raw << 16) | (values[i] & 0xFFFFL);
            }
        }
        return switch (kind) {
            case "float32" -> Float.intBitsToFloat((int) raw);
            case "float64" -> Double.longBitsToDouble(raw);
            case "uint32" -> raw & 0xFFFFFFFFL;
            case "int32" -> (int) raw;
            case "uint64" -> raw;
            case "int64" -> raw;
            case "uint16" -> values[base] & 0xFFFF;
            case "int16" -> (short) values[base];
            default -> null;
        };
    }

    /**
     * 位区行写入：逐个 {@code b0..bN} 布尔值。
     *
     * @param row    行
     * @param values 位值
     */
    static void putBits(Map<String, Object> row, boolean[] values) {
        if (values == null) {
            return;
        }
        for (int i = 0; i < values.length; i++) {
            row.put("b" + i, values[i]);
        }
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

    /**
     * 区列表归一。
     *
     * @param collection 原始集合
     * @return 区配置列表
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> toAreaList(Collection<?> collection) {
        List<Map<String, Object>> result = new ArrayList<>(collection.size());
        for (Object item : collection) {
            if (item instanceof Map) {
                result.add(new LinkedHashMap<>((Map<String, Object>) item));
            }
        }
        return result;
    }

    private static String text(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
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

    private static int intValue(Map<String, Object> config, String key, int defaultValue) {
        Integer value = integer(config, key);
        return value == null ? defaultValue : value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
