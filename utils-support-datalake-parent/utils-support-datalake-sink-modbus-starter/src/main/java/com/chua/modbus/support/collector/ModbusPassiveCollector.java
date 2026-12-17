package com.chua.modbus.support.collector;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.datalake.support.spi.collection.PassiveCollector;
import com.chua.modbus.support.ModbusException;
import com.chua.modbus.support.ModbusProtocol;
import com.chua.modbus.support.ModbusSetting;
import com.chua.modbus.support.server.ListeningModbusDataStore;
import com.chua.modbus.support.server.MemoryModbusDataStore;
import com.chua.modbus.support.server.ModbusDataStore;
import com.chua.modbus.support.server.ModbusServer;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Modbus 被动采集器：本进程做从站（服务端），设备/上位机写入后立即投递管线。
 *
 * <p>与 {@link ModbusActiveCollector} 对称：主动侧由采集器轮询四区，本实现反过来
 * 由设备把数据写进我们的数据区。实现方式是在从站数据区外包一层
 * {@link ListeningModbusDataStore}，写入成功后同步产出一行：</p>
 *
 * <pre>{@code
 * {"holding_area":"holding","address":0,"values":[11,22],"value0":11,"value1":22,
 *  "_modbus_area":"holding","_modbus_address":0,"_modbus_unit":1,"_modbus_timestamp":1765...}
 * }</pre>
 *
 * <p>配置（{@code config} 表，均可省略）：{@code host}（缺省 {@code 127.0.0.1}，需要
 * 局域网设备接入时显式改 {@code 0.0.0.0}；缺回环是默认安全阀）、{@code port}（缺省 502）、
 * {@code protocol}（{@code tcp}/{@code udp}）、{@code unitId}（缺省 1）、
 * {@code source}（映射键，缺省 {@code modbus}）、{@code dataSize}（数据区大小，缺省 65536）。</p>
 *
 * <p>投递语义：写入事件在从站线程内同步交给 {@code DataHandler}；处理器抛异常只计失败，
 * 不回异常给设备（设备写已成功，不能因采集侧故障让设备重试）。未绑定管线时只计 skipped。</p>
 *
 * <p><b>事件粒度 = 单个寄存器/位</b>：j2mod 的过程映像按单元逐个写数据区
 * （{@code setRegister}/{@code setCoil} 每次只写 1 个），因此设备一次「写 2 个寄存器」
 * 会产出 2 条事件（分别带各自地址与值），行里 {@code values} 长度为 1、
 * {@code _modbus_address} 是该寄存器的地址。这与「按变化点采集」一致，不做窗口合并。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("modbus")
public class ModbusPassiveCollector implements PassiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "MODBUS";

    /**
     * 缺省监听地址：回环（默认安全阀，局域网接入需显式配置）。
     */
    public static final String DEFAULT_HOST = "127.0.0.1";

    /**
     * 缺省端口。
     */
    public static final int DEFAULT_PORT = ModbusSetting.DEFAULT_PORT;

    /**
     * 缺省数据区大小。
     */
    private static final int DEFAULT_DATA_SIZE = MemoryModbusDataStore.DEFAULT_SIZE;

    private volatile String host = DEFAULT_HOST;

    private volatile int port = DEFAULT_PORT;

    private volatile String protocolName = "tcp";

    private volatile int unitId = ModbusSetting.DEFAULT_UNIT_ID;

    private volatile int dataSize = DEFAULT_DATA_SIZE;

    private volatile String source = "modbus";

    private volatile ModbusServer server;

    private final AtomicBoolean running = new AtomicBoolean(false);

    private final Map<String, String> sourceToPipeline = new ConcurrentHashMap<>();

    private final AtomicLong receivedCount = new AtomicLong();

    private final AtomicLong eventCount = new AtomicLong();

    private final AtomicLong failureCount = new AtomicLong();

    private final AtomicLong skippedCount = new AtomicLong();

    private volatile DataHandler handler;

    private volatile String lastError;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public ModbusPassiveCollector() {
    }

    @Override
    public String protocol() {
        return PROTOCOL;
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
        text = textOf(config, "protocol");
        if (text != null) {
            protocolName = text.toLowerCase(Locale.ROOT);
        }
        value = intOf(config, "unitId");
        if (value != null) {
            unitId = value;
        }
        value = intOf(config, "dataSize");
        if (value != null && value > 0) {
            dataSize = value;
        }
        text = textOf(config, "source");
        if (text != null) {
            source = text;
        }
    }

    @Override
    public void start() throws Exception {
        if (running.get()) {
            return;
        }
        ModbusSetting setting = ModbusSetting.of(host, port).setProtocol(protocolOf(protocolName)).setUnitId(unitId);
        setting.validate();
        ModbusServer created = ModbusServer.create(setting);
        created.setUnitId(unitId);
        ModbusDataStore store = new ListeningModbusDataStore(new MemoryModbusDataStore(dataSize), this::onWrite);
        created.setDataStore(store);
        try {
            created.start();
        } catch (RuntimeException e) {
            created.stop();
            throw e;
        }
        this.server = created;
        running.set(true);
        log.info("[datalake-modbus] 被动采集已启动: {}:{} ({}, unitId={}, source={})",
                host, port, protocolName, unitId, source);
    }

    @Override
    public void stop() {
        if (!running.getAndSet(false)) {
            return;
        }
        ModbusServer current = this.server;
        this.server = null;
        if (current != null) {
            try {
                current.stop();
            } catch (RuntimeException e) {
                log.debug("[datalake-modbus] 停止从站异常，已忽略: {}", e.getMessage());
            }
        }
        log.info("[datalake-modbus] 被动采集已停止: events={}, failures={}", eventCount.get(), failureCount.get());
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerMapping(String source, String pipelineId) {
        if (blank(source) || blank(pipelineId)) {
            return;
        }
        sourceToPipeline.put(source, pipelineId);
    }

    @Override
    public void unregisterMapping(String source) {
        if (blank(source)) {
            return;
        }
        sourceToPipeline.remove(source);
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(sourceToPipeline);
    }

    @Override
    public Set<String> subscribedSources() {
        return Set.copyOf(sourceToPipeline.keySet());
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", PROTOCOL);
        status.put("running", running.get());
        status.put("source", source);
        status.put("host", host);
        status.put("port", port);
        status.put("transport", protocolName);
        status.put("unitId", unitId);
        status.put("mappings", Map.copyOf(sourceToPipeline));
        status.put("received", receivedCount.get());
        status.put("delivered", eventCount.get());
        status.put("eventCount", eventCount.get());
        status.put("failureCount", failureCount.get());
        status.put("skippedCount", skippedCount.get());
        status.put("lastError", lastError);
        return status;
    }

    /**
     * 从站写入事件：拼一行并投递给管线。
     *
     * @param event 写入事件
     */
    private void onWrite(ListeningModbusDataStore.WriteEvent event) {
        receivedCount.incrementAndGet();
        Map<String, Object> row = new LinkedHashMap<>();
        List<Object> values = new ArrayList<>();
        if (event.values() instanceof int[] registers) {
            for (int i = 0; i < registers.length; i++) {
                values.add(registers[i]);
                row.put("value" + i, registers[i]);
            }
        } else if (event.values() instanceof boolean[] bits) {
            for (int i = 0; i < bits.length; i++) {
                values.add(bits[i]);
                row.put("value" + i, bits[i]);
            }
        }
        row.put("values", values);
        row.put("address", event.address());
        row.put("area", event.area());
        row.put("_modbus_area", event.area());
        row.put("_modbus_address", event.address());
        row.put("_modbus_unit", unitId);
        row.put("_modbus_timestamp", event.timestamp());

        String pipelineId = resolvePipeline();
        DataHandler current = handler;
        if (pipelineId == null || current == null) {
            skippedCount.incrementAndGet();
            return;
        }
        try {
            DataEnvelope envelope = new DataEnvelope(row);
            envelope.setPipelineId(pipelineId);
            envelope.setTimestamp(event.timestamp());
            envelope.setTopics(Set.of("modbus"));
            envelope.setTraceId("modbus-" + (eventCount.get() + 1));
            envelope.addTrace("[MODBUS] passive write " + event.area() + "@" + event.address()
                    + " unit=" + unitId);
            current.handle(pipelineId, envelope);
            eventCount.incrementAndGet();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-modbus] 写入事件投递失败: {}", t.getMessage());
        }
    }

    /**
     * 解析映射键对应的管线：精确命中优先，只有一个映射时直接用它。
     *
     * @return 管线标识，未绑定返回 null
     */
    private String resolvePipeline() {
        String exact = sourceToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return sourceToPipeline.size() == 1 ? sourceToPipeline.values().iterator().next() : null;
    }

    private static ModbusProtocol protocolOf(String name) {
        if (name == null || name.isBlank()) {
            return ModbusProtocol.TCP;
        }
        try {
            return ModbusProtocol.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ModbusException("Modbus 被动采集器不支持的传输: " + name + "（可选 tcp/udp）");
        }
    }

    private static String textOf(Map<String, Object> config, String key) {
        Object value = config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Integer intOf(Map<String, Object> config, String key) {
        Object value = config.get(key);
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

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
