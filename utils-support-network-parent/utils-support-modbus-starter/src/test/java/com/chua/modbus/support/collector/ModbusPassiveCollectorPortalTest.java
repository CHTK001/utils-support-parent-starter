package com.chua.modbus.support.collector;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.modbus.support.ModbusClient;
import com.chua.modbus.support.ModbusException;
import com.chua.modbus.support.ModbusSetting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Modbus 被动采集器门户测试：真实 TCP 从站与本模块真实客户端，不 mock 协议。
 *
 * <p>覆盖：设备写多寄存器 → 事件带区/地址/值投递到映射管线；写越界被从站拒绝时
 * **不产生事件**（失败写不能当设备上报）；单线圈写入走 coil 区；状态计数与停止后端口释放。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ModbusPassiveCollectorPortalTest {

    private ModbusPassiveCollector collector;

    @AfterEach
    void tearDown() {
        if (collector != null) {
            collector.stop();
            collector = null;
        }
    }

    @Test
    void writesShouldBecomeEventsWithAreaAndValues() throws Exception {
        int port = freePort();
        List<DataEnvelope> events = Collections.synchronizedList(new ArrayList<>());
        List<String> pipelines = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        config.put("port", port);
        config.put("protocol", "tcp");
        config.put("unitId", 1);
        config.put("source", "modbus");
        // 数据区收窄到 32：越界写被从站拒绝，便于验证「失败写不产生事件」
        config.put("dataSize", 32);

        collector = new ModbusPassiveCollector();
        collector.configure(config);
        collector.setHandler((pipelineId, envelope) -> {
            pipelines.add(pipelineId);
            events.add(envelope);
        });
        collector.registerMapping("modbus", "pipe-modbus");
        collector.start();
        assertTrue(collector.isRunning(), "被动采集器应已启动");

        try (ModbusClient client = ModbusClient.create(ModbusSetting.of("127.0.0.1", port).setUnitId(1))) {
            client.connect();
            assertThrows(ModbusException.class, () -> client.writeMultipleRegisters(1, 40, new int[]{1, 2}),
                    "越界写应被从站拒绝");
            Thread.sleep(300);
            assertEquals(0, events.size(), "被拒绝的写不能产生采集事件");

            client.writeMultipleRegisters(1, 0, new int[]{11, 22});
            // 过程映像按单元逐个写数据区：一次写 2 个寄存器 → 2 条事件（各自地址与值）
            await(() -> events.size() >= 2, 5_000, "寄存器写入事件");
            client.writeSingleCoil(1, 8, true);
            await(() -> events.size() >= 3, 5_000, "线圈写入事件");
        }

        DataEnvelope firstEnv = events.get(0);
        Map<String, Object> first = firstEnv.getParsed();
        assertEquals("holding", first.get("_modbus_area"));
        assertEquals(0, first.get("_modbus_address"));
        assertEquals(1, first.get("_modbus_unit"));
        assertEquals(List.of(11), first.get("values"));
        assertEquals(11, first.get("value0"));
        assertEquals("pipe-modbus", firstEnv.getPipelineId());
        assertEquals("pipe-modbus", pipelines.get(0));

        Map<String, Object> second = events.get(1).getParsed();
        assertEquals("holding", second.get("_modbus_area"));
        assertEquals(1, second.get("_modbus_address"), "第二个寄存器必须带自己的地址");
        assertEquals(List.of(22), second.get("values"));

        Map<String, Object> coil = events.get(2).getParsed();
        assertEquals("coil", coil.get("_modbus_area"));
        assertEquals(8, coil.get("_modbus_address"));
        assertEquals(List.of(true), coil.get("values"));

        Map<String, Object> status = collector.getStatus();
        assertEquals(3, ((Number) status.get("received")).intValue(), "接收计数应记录全部写入事件");
        assertEquals(3, ((Number) status.get("delivered")).intValue(), "投递计数应等于成功事件数");
        assertEquals("MODBUS", status.get("protocol"));

        collector.stop();
        assertFalse(collector.isRunning(), "stop 后应不再是运行态");
        assertThrows(Exception.class, () -> {
            try (ModbusClient after = ModbusClient.create(ModbusSetting.of("127.0.0.1", port).setUnitId(1))) {
                after.connect();
                after.writeSingleRegister(1, 0, 1);
            }
        }, "停止后端口应释放，客户端连接或写入应失败");
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void await(Check check, long timeoutMillis, String what) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("等待超时: " + what);
    }

    /**
     * 布尔断言条件。
     */
    @FunctionalInterface
    private interface Check {
        boolean ok();
    }
}
