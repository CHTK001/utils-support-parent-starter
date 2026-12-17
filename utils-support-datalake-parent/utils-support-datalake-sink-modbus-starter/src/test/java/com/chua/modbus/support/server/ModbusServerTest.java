package com.chua.modbus.support.server;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.definition.DescribeOptional;
import com.chua.common.support.spi.definition.ServiceDefinition;
import com.chua.modbus.support.ModbusClient;
import com.chua.modbus.support.ModbusException;
import com.chua.modbus.support.ModbusProtocol;
import com.chua.modbus.support.ModbusSetting;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModbusServer} 门户测试：注册、生命周期与回环数据区。
 *
 * <p>门户入口 = {@code ModbusServer.create(setting)} 按协议选实现后
 * {@code start/isRunning/setDataStore/close}。真实回环：起 TCP 从站并
 * 预置内存数据区，客户端读取必须与预置一致；空配置显式失败、
 * {@code Server} SPI 同一实现（modbus 别名）可取到。</p>
 */
class ModbusServerTest {

    @Test
    void tcpServerIsRegistered() {
        Set<String> names = ServiceProvider.of(ModbusServer.class).getExtensions();
        assertTrue(names.contains("MODBUS-TCP"), "注册表必须含 MODBUS-TCP，实际 " + names);
        assertTrue(names.contains("MODBUS-UDP"), "注册表必须含 MODBUS-UDP，实际 " + names);
        Set<String> serverNames = ServiceProvider.of(
                com.chua.common.support.network.server.Server.class).getExtensions();
        assertTrue(serverNames.contains("MODBUS"), "Server 注册表必须含 MODBUS，实际 " + serverNames);
    }

    @Test
    void tcpParamsCarryUnitIdAndPoolSize() {
        ServiceDefinition definition = ServiceProvider.of(ModbusServer.class).getDefinition("modbus-tcp");
        assertNotNull(definition, "MODBUS-TCP 定义必须可取");
        assertEquals("Modbus TCP 从站", definition.getDescribe());
        assertEquals(
                java.util.List.of(
                        new DescribeOptional("unitId", "1", "从站地址（0-255）", "number"),
                        new DescribeOptional("poolSize", "8", "连接处理线程数（最小 1）", "number")),
                definition.getDescribeOptional(),
                "TCP 参数模板必须含 unitId 与 poolSize 的名称/默认值/说明/类型");
    }

    @Test
    void udpParamsCarryOnlyUnitId() {
        ServiceDefinition definition = ServiceProvider.of(ModbusServer.class).getDefinition("modbus-udp");
        assertNotNull(definition, "MODBUS-UDP 定义必须可取");
        assertEquals("Modbus UDP 从站", definition.getDescribe());
        assertEquals(
                java.util.List.of(new DescribeOptional("unitId", "1", "从站地址（0-255）", "number")),
                definition.getDescribeOptional(),
                "UDP 参数模板只含 unitId，不得带 TCP 专属的 poolSize");
    }

    @Test
    void nullSettingFailsExplicitly() {
        ModbusException thrown = assertThrows(ModbusException.class,
                () -> ModbusServer.create(null),
                "空配置必须显式失败");
        assertTrue(thrown.getMessage().contains("不能为空"),
                "失败信息必须点名配置为空，实际 " + thrown.getMessage());
    }

    @Test
    void lifecycleAndDataStoreServeClient() throws Exception {
        int port = freePort();
        ModbusServer server = ModbusServer.create(
                ModbusSetting.of("127.0.0.1", port).setUnitId(1).setProtocol(ModbusProtocol.TCP));
        assertNotNull(server);
        assertFalse(server.isRunning(), "未启动前不得运行中");
        MemoryModbusDataStore store = new MemoryModbusDataStore();
        store.writeHoldingRegisters(0, new int[]{42});
        server.setDataStore(store);
        server.start();
        assertTrue(server.isRunning(), "启动后必须运行中");
        assertEquals(1, server.getUnitId());
        ModbusClient client = ModbusClient.create(
                ModbusSetting.of("127.0.0.1", port).setUnitId(1).setProtocol(ModbusProtocol.TCP));
        try {
            client.connect();
            assertArrayEquals(new int[]{42}, client.readHoldingRegisters(1, 0, 1),
                    "经客户端读取必须与预置数据区一致");
        } finally {
            client.close();
            server.close();
        }
        assertFalse(server.isRunning(), "关闭后不得仍在运行");
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
