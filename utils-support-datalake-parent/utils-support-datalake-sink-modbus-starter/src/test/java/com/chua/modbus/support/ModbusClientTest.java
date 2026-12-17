package com.chua.modbus.support;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.modbus.support.server.MemoryModbusDataStore;
import com.chua.modbus.support.server.ModbusServer;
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
 * {@link ModbusClient} 门户测试：TCP 回环读写真实往返。
 *
 * <p>门户入口 = {@code ModbusClient.create(setting)} 按协议选实现后
 * {@code connect/read/write}。真实回环：同进程起本模块
 * {@code ModbusServer} 从站（TCP 四区内存数据区），客户端连接后读四区
 * 与写入后回读逐项一致，不 mock Modbus 协议本身。
 * 非法配置 {@code create(null)} 显式抛 {@code ModbusException}。</p>
 */
class ModbusClientTest {

    @Test
    void tcpClientIsRegistered() {
        Set<String> names = ServiceProvider.of(ModbusClient.class).getExtensions();
        assertTrue(names.contains("MODBUS-TCP"), "注册表必须含 MODBUS-TCP，实际 " + names);
        assertTrue(names.contains("MODBUS-UDP"), "注册表必须含 MODBUS-UDP，实际 " + names);
    }

    @Test
    void nullSettingFailsExplicitly() {
        ModbusException thrown = assertThrows(ModbusException.class,
                () -> ModbusClient.create(null),
                "空配置必须显式失败");
        assertTrue(thrown.getMessage().contains("不能为空"),
                "失败信息必须点名配置为空，实际 " + thrown.getMessage());
    }

    @Test
    void tcpRoundTripReadsAndWrites() throws Exception {
        int port = freePort();
        ModbusServer server = ModbusServer.create(
                ModbusSetting.of("127.0.0.1", port).setUnitId(1).setProtocol(ModbusProtocol.TCP));
        MemoryModbusDataStore store = new MemoryModbusDataStore();
        store.writeHoldingRegisters(0, new int[]{258, 259});
        store.writeInputRegisters(0, new int[]{10, 30});
        store.writeCoils(0, new boolean[]{true, false});
        store.writeDiscreteInputs(0, new boolean[]{true, false});
        server.setDataStore(store);
        server.start();
        assertTrue(server.isRunning(), "服务端启动后必须运行中");
        ModbusClient client = ModbusClient.create(
                ModbusSetting.of("127.0.0.1", port).setUnitId(1).setProtocol(ModbusProtocol.TCP));
        try {
            client.connect();
            assertTrue(client.isConnected(), "客户端连接后必须已连接");
            assertArrayEquals(new int[]{258, 259}, client.readHoldingRegisters(1, 0, 2));
            assertArrayEquals(new int[]{10, 30}, client.readInputRegisters(1, 0, 2));
            assertArrayEquals(new boolean[]{true, false}, client.readCoils(1, 0, 2));
            assertArrayEquals(new boolean[]{true, false}, client.readDiscreteInputs(1, 0, 2));
            client.writeSingleRegister(1, 5, 777);
            assertArrayEquals(new int[]{777}, client.readHoldingRegisters(1, 5, 1),
                    "写入寄存器后回读必须一致");
            client.writeSingleCoil(1, 3, true);
            assertArrayEquals(new boolean[]{true}, client.readCoils(1, 3, 1),
                    "写入线圈后回读必须一致");
        } finally {
            client.close();
            server.close();
        }
        assertFalse(server.isRunning(), "服务端关闭后不得仍在运行");
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
