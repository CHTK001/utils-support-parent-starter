package com.chua.rfid.support.collector;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.script.ScriptProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.modbus.support.ModbusSetting;
import com.chua.modbus.support.server.MemoryModbusDataStore;
import com.chua.modbus.support.server.ModbusServer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link MethaneActiveCollector} 门户测试。
 *
 * <p>真实回环两条路：轮询路起本仓 Modbus 从站（保持寄存器预置湿度/温度/CH4 原值），
 * 采集器经 Modbus 门面读 7 个寄存器并由内置解析器归一投递；上报路以真 socket
 * 往监听口发说明书 §5.4 示例帧，断言温湿度读数行，不 mock 协议与解析。</p>
 *
 * @author CH
 */
class MethaneActiveCollectorPortalTest {

    /**
     * 轮询投递：寄存器原值经解析器归一为行（湿度 25.4、温度 17.5、CH4 18.9）。
     */
    @Test
    void pollsRegistersAndDeliversRow() throws Exception {
        ModbusServer server = startServer();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        MethaneActiveCollector collector = new MethaneActiveCollector();
        try {
            collector.configure(Map.of(
                    "mode", "poll",
                    "host", "127.0.0.1",
                    "port", serverPort(server),
                    "unitId", 1,
                    "parser", "modbus",
                    "interval", 200));
            collector.registerMapping("methane-src", "p-methane");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            awaitDelivered(delivered, 1, 15_000);
        } finally {
            collector.stop();
            server.close();
        }
        assertTrue(!delivered.isEmpty(), "轮询应至少投递一行");
        Map<String, Object> row = delivered.get(0).getParsed();
        assertEquals(18.9, ((Number) row.get("ch4Ppm")).doubleValue(), 0.001);
        assertEquals(17.5, ((Number) row.get("tempC")).doubleValue(), 0.001);
        assertEquals(25.4, ((Number) row.get("humidityRh")).doubleValue(), 0.001);
        assertEquals("poll", row.get("_methane_channel"));
        Map<String, Object> status = collector.getStatus();
        assertEquals(1L, ((Number) status.get("delivered")).longValue());
    }

    /**
     * 上报投递：真 socket 发说明书示例帧，温湿度行应被解析投递。
     */
    @Test
    void receivesReportFrameAndDeliversRow() throws Exception {
        int listenPort = freePort();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        MethaneActiveCollector collector = new MethaneActiveCollector();
        try {
            collector.configure(Map.of(
                    "mode", "push",
                    "listenPort", listenPort,
                    "parser", "modbus",
                    "interval", 1000));
            collector.registerMapping("methane-src", "p-methane");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            awaitListening(listenPort, 10_000);
            try (Socket socket = new Socket("127.0.0.1", listenPort)) {
                socket.getOutputStream().write(exampleReportFrame());
                socket.getOutputStream().flush();
            }
            awaitDelivered(delivered, 1, 15_000);
        } finally {
            collector.stop();
        }
        assertTrue(!delivered.isEmpty(), "上报帧应至少投递一行");
        Map<String, Object> row = delivered.get(0).getParsed();
        assertEquals(-10.1, ((Number) row.get("tempC")).doubleValue(), 0.001);
        assertEquals(65.8, ((Number) row.get("humidityRh")).doubleValue(), 0.001);
        assertEquals("push", row.get("_methane_channel"));
        assertEquals("AB4EA3250000", row.get("deviceId"));
    }

    /**
     * 脚本轮询投递：寄存器原值经 groovy 脚本归一为行（脚本自带倍率并打脚本标记）。
     */
    @Test
    void pollsRegistersWithScriptParser(@TempDir Path dir) throws Exception {
        assumeGroovyAvailable();
        Path script = dir.resolve("methane-script.groovy");
        Files.writeString(script, """
                def regs = registers
                return [
                    deviceId: deviceId,
                    ch4Ppm: regs[6] * 0.1,
                    tempC: regs[1] * 0.1,
                    humidityRh: regs[0] * 0.1,
                    via: 'scripted'
                ]
                """, StandardCharsets.UTF_8);
        ModbusServer server = startServer();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        MethaneActiveCollector collector = new MethaneActiveCollector();
        try {
            collector.configure(Map.of(
                    "mode", "poll",
                    "host", "127.0.0.1",
                    "port", serverPort(server),
                    "unitId", 1,
                    "parserScript", script.toString(),
                    "parserEngine", "groovy",
                    "parserMode", "script",
                    "interval", 200));
            collector.registerMapping("methane-src", "p-methane");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            awaitDelivered(delivered, 1, 15_000);
        } catch (AssertionError timeout) {
            throw new AssertionError(timeout.getMessage() + "，status=" + collector.getStatus(), timeout);
        } finally {
            collector.stop();
            server.close();
        }
        assertTrue(!delivered.isEmpty(), "脚本轮询应至少投递一行");
        Map<String, Object> row = delivered.get(0).getParsed();
        assertEquals(18.9, ((Number) row.get("ch4Ppm")).doubleValue(), 0.001);
        assertEquals("script", collector.getStatus().get("parser"));
    }

    /**
     * 脚本上报投递：真 socket 发说明书示例帧，脚本归一温湿度后投递。
     */
    @Test
    void receivesReportFrameWithScriptParser(@TempDir Path dir) throws Exception {
        assumeGroovyAvailable();
        Path script = dir.resolve("methane-frame.groovy");
        Files.writeString(script, """
                def b = payload
                def tempRaw = ((b[16] & 0xff) << 24) | ((b[17] & 0xff) << 16) | ((b[18] & 0xff) << 8) | (b[19] & 0xff)
                def humRaw = ((b[20] & 0xff) << 24) | ((b[21] & 0xff) << 16) | ((b[22] & 0xff) << 8) | (b[23] & 0xff)
                def hex = '0123456789ABCDEF'
                def dev = ''
                for (int i = 3; i < 9; i++) {
                    int v = b[i] & 0xff
                    dev += hex.charAt(v >> 4).toString() + hex.charAt(v & 0x0f).toString()
                }
                return [deviceId: dev, tempC: tempRaw * 0.1, humidityRh: humRaw * 0.1, via: 'scripted']
                """, StandardCharsets.UTF_8);
        int listenPort = freePort();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        MethaneActiveCollector collector = new MethaneActiveCollector();
        try {
            collector.configure(Map.of(
                    "mode", "push",
                    "listenPort", listenPort,
                    "parserScript", script.toString(),
                    "parserEngine", "groovy",
                    "parserMode", "script",
                    "interval", 1000));
            collector.registerMapping("methane-src", "p-methane");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            awaitListening(listenPort, 10_000);
            try (Socket socket = new Socket("127.0.0.1", listenPort)) {
                socket.getOutputStream().write(exampleReportFrame());
                socket.getOutputStream().flush();
            }
            awaitDelivered(delivered, 1, 15_000);
        } catch (AssertionError timeout) {
            throw new AssertionError(timeout.getMessage() + "，status=" + collector.getStatus(), timeout);
        } finally {
            collector.stop();
        }
        assertTrue(!delivered.isEmpty(), "脚本上报应至少投递一行");
        Map<String, Object> row = delivered.get(0).getParsed();
        assertEquals(-10.1, ((Number) row.get("tempC")).doubleValue(), 0.001);
        assertEquals(65.8, ((Number) row.get("humidityRh")).doubleValue(), 0.001);
        assertEquals("AB4EA3250000", row.get("deviceId"));
    }

    /**
     * bean 脚本轮询投递：Groovy 脚本类经 ScriptMarker 造一次实例，自带 parse 方法归一寄存器。
     */
    @Test
    void pollsRegistersWithBeanScriptParser() throws Exception {
        assumeGroovyAvailable();
        String beanSource = """
                class BeanMethaneParser {
                    def parse(Map input) {
                        def regs = input.registers
                        return [
                            deviceId: input.deviceId,
                            ch4Ppm: regs[6] * 0.1,
                            tempC: regs[1] * 0.1,
                            humidityRh: regs[0] * 0.1,
                            via: 'bean'
                        ]
                    }
                }
                """;
        ModbusServer server = startServer();
        List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
        MethaneActiveCollector collector = new MethaneActiveCollector();
        try {
            collector.configure(Map.of(
                    "mode", "poll",
                    "host", "127.0.0.1",
                    "port", serverPort(server),
                    "unitId", 1,
                    "parserScript", beanSource,
                    "parserEngine", "groovy",
                    "parserMode", "bean",
                    "interval", 200));
            collector.registerMapping("methane-src", "p-methane");
            collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
            collector.start(0);
            awaitDelivered(delivered, 1, 15_000);
        } catch (AssertionError timeout) {
            throw new AssertionError(timeout.getMessage() + "，status=" + collector.getStatus(), timeout);
        } finally {
            collector.stop();
            server.close();
        }
        assertTrue(!delivered.isEmpty(), "bean 脚本轮询应至少投递一行");
        Map<String, Object> row = delivered.get(0).getParsed();
        assertEquals(18.9, ((Number) row.get("ch4Ppm")).doubleValue(), 0.001);
        assertEquals(17.5, ((Number) row.get("tempC")).doubleValue(), 0.001);
        assertEquals(25.4, ((Number) row.get("humidityRh")).doubleValue(), 0.001);
        assertEquals("script", collector.getStatus().get("parser"));
    }

    private static void assumeGroovyAvailable() {
        Set<String> engines = ServiceProvider.of(ScriptProvider.class).getExtensions();
        Assumptions.assumeTrue(engines.stream().anyMatch(n -> n.equalsIgnoreCase("groovy")),
                "groovy 脚本引擎未装配（注册表 " + engines + "），本类跳过并标未实测");
    }

    /**
     * 上报模式缺 listenPort：启动应明确失败，不静默空跑。
     */
    @Test
    void pushWithoutListenPortFailsFast() {
        MethaneActiveCollector collector = new MethaneActiveCollector();
        collector.configure(Map.of("mode", "push", "parser", "modbus"));
        try {
            collector.start(0);
            fail("上报模式缺 listenPort 时启动必须失败");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("listenPort"), expected.getMessage());
        } catch (Exception unexpected) {
            fail("应抛 IllegalStateException，实际: " + unexpected);
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static ModbusServer startServer() throws Exception {
        ModbusSetting setting = ModbusSetting.of("127.0.0.1", freePort()).setUnitId(1);
        ModbusServer server = ModbusServer.create(setting);
        MemoryModbusDataStore store = new MemoryModbusDataStore();
        // 说明书 §4.3 示例口径：湿度 0000H=254(25.4%RH)、温度 0001H=175(17.5℃)、CH4 0006H=189(18.9ppm)
        store.writeHoldingRegisters(0, new int[]{254, 175, 0, 0, 0, 0, 189});
        server.setDataStore(store);
        server.start();
        return server;
    }

    private static int serverPort(ModbusServer server) {
        try {
            java.lang.reflect.Field field = findField(server.getClass(), "setting");
            if (field != null) {
                field.setAccessible(true);
                Object serverSetting = field.get(server);
                Object port = serverSetting.getClass().getMethod("getPort").invoke(serverSetting);
                if (port instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // 回落空闲口扫描由 startServer 的 freePort 已保证，回落 0 将使连接失败显形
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

    /**
     * 说明书 §5.4 示例上报帧（48 字节数据区，温度 0000ff9b=-10.1℃、湿度 00000292=65.8%RH）。
     *
     * @return 示例帧字节
     */
    private static byte[] exampleReportFrame() {
        byte[] data = new byte[48];
        putInt32(data, 0, -101);
        putInt32(data, 4, 658);
        byte[] frame = new byte[16 + 48 + 1];
        frame[0] = (byte) 0xFE;
        frame[1] = (byte) 0xDC;
        frame[2] = 0x01;
        byte[] deviceId = {(byte) 0xAB, (byte) 0x4E, (byte) 0xA3, (byte) 0x25, 0x00, 0x00};
        System.arraycopy(deviceId, 0, frame, 3, 6);
        frame[9] = 0; frame[10] = 0; frame[11] = 0; frame[12] = 5;
        frame[13] = 0; frame[14] = 48;
        frame[15] = 0x30;
        System.arraycopy(data, 0, frame, 16, 48);
        frame[64] = 0;
        return frame;
    }

    private static void putInt32(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 24);
        target[offset + 1] = (byte) (value >>> 16);
        target[offset + 2] = (byte) (value >>> 8);
        target[offset + 3] = (byte) value;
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

    private static void awaitListening(int port, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            try (Socket probe = new Socket("127.0.0.1", port)) {
                return;
            } catch (Exception ignored) {
                Thread.sleep(100);
            }
        }
    }
}
