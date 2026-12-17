package com.chua.modbus.support.collector;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.modbus.support.ModbusSetting;
import com.chua.modbus.support.server.MemoryModbusDataStore;
import com.chua.modbus.support.server.ModbusServer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link ModbusActiveCollector} 门户测试。
 *
 * <p>真实回环：起本模块 {@code ModbusServer} 从站（TCP 四区内存数据区），
 * 采集器按结构化 areas 轮询四区并投递，断言业务行内容（保持/输入寄存器、线圈、离散输入），
 * 不 mock Modbus 协议本身。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ModbusActiveCollectorPortalTest {

    /**
     * 四区轮询：四区各产出一行，值与从站数据区一致。
     */
    @Test
    void pollsAllFourAreas() throws Exception {
        ModbusServer server = startServer();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        ModbusActiveCollector collector = new ModbusActiveCollector();
        try {
            collector.configure(pollConfig(serverPort(server)));
            collector.registerMapping("modbus-src", "p-modbus");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            awaitDelivered(delivered, 4, 15_000);
        } finally {
            collector.stop();
            server.close();
        }
        assertEquals(4, delivered.size(), "四区各应投递一行，实际: " + delivered.size());
        assertArea(delivered, "holding", "r0", 258);
        assertArea(delivered, "input", "r1", 30);
        assertArea(delivered, "coil", "b0", true);
        assertArea(delivered, "discrete", "b1", false);
        Map<String, Object> status = collector.getStatus();
        assertEquals(4L, ((Number) status.get("delivered")).longValue());
    }

    /**
     * 缺 areas 配置：启动应明确失败，不静默空跑。
     */
    @Test
    void missingAreasFailsFast() {
        ModbusActiveCollector collector = new ModbusActiveCollector();
        collector.configure(Map.of("host", "127.0.0.1", "port", 502, "protocol", "tcp"));
        try {
            collector.start(0);
            fail("缺 areas 配置时启动必须失败");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("areas"), expected.getMessage());
        }
    }

    private static int freePort() throws Exception {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static ModbusServer startServer() throws Exception {
        ModbusSetting setting = ModbusSetting.of("127.0.0.1", freePort()).setUnitId(1);
        ModbusServer server = ModbusServer.create(setting);
        MemoryModbusDataStore store = new MemoryModbusDataStore();
        store.writeHoldingRegisters(0, new int[]{258, 259});
        store.writeInputRegisters(0, new int[]{10, 30});
        store.writeCoils(0, new boolean[]{true, false});
        store.writeDiscreteInputs(0, new boolean[]{true, false});
        server.setDataStore(store);
        server.start();
        return server;
    }

    private static int serverPort(ModbusServer server) {
        // 服务端启动后把实际端口回写到内部 ServerSetting；本门户经反射读回
        try {
            java.lang.reflect.Field field = server.getClass().getSuperclass() != null
                    ? findField(server.getClass(), "setting") : null;
            if (field != null) {
                field.setAccessible(true);
                Object serverSetting = field.get(server);
                Object port = serverSetting.getClass().getMethod("getPort").invoke(serverSetting);
                if (port instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // 回落到探活端口扫描
        }
        return 0;
    }

    private static java.lang.reflect.Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static Map<String, Object> pollConfig(int port) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        config.put("port", port);
        config.put("protocol", "tcp");
        config.put("unitId", 1);
        config.put("interval", 200);
        List<Object> areas = new ArrayList<>();
        areas.add(Map.of("area", "holding", "address", 0, "quantity", 2));
        areas.add(Map.of("area", "input", "address", 0, "quantity", 2));
        areas.add(Map.of("area", "coil", "address", 0, "quantity", 2));
        areas.add(Map.of("area", "discrete", "address", 0, "quantity", 2));
        config.put("areas", areas);
        return config;
    }

    private static void awaitDelivered(List<DataEnvelope> delivered, int expected, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (delivered.size() >= expected) {
                return;
            }
            Thread.sleep(100);
        }
    }

    private static void assertArea(List<DataEnvelope> delivered, String area, String key, Object expected) {
        DataEnvelope row = delivered.stream()
                .filter(envelope -> area.equals(envelope.getParsed().get("_modbus_area")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺区行: " + area + "，实际行数=" + delivered.size()));
        assertEquals(expected, row.getParsed().get(key), "区 " + area + " 字段 " + key + " 应为从站原值");
    }
}
