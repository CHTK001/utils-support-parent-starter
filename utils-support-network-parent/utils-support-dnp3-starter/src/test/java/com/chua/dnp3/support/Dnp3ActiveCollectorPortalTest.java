package com.chua.dnp3.support;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.DataHandler;
import io.stepfunc.dnp3.AddressFilter;
import io.stepfunc.dnp3.AnalogInput;
import io.stepfunc.dnp3.AnalogInputConfig;
import io.stepfunc.dnp3.BinaryInput;
import io.stepfunc.dnp3.BinaryInputConfig;
import io.stepfunc.dnp3.CommandStatus;
import io.stepfunc.dnp3.ControlHandler;
import io.stepfunc.dnp3.Database;
import io.stepfunc.dnp3.EventBufferConfig;
import io.stepfunc.dnp3.EventClass;
import io.stepfunc.dnp3.Flags;
import io.stepfunc.dnp3.FreezeResult;
import io.stepfunc.dnp3.LinkErrorMode;
import io.stepfunc.dnp3.Outstation;
import io.stepfunc.dnp3.OutstationApplication;
import io.stepfunc.dnp3.OutstationConfig;
import io.stepfunc.dnp3.OutstationFeatures;
import io.stepfunc.dnp3.OutstationInformation;
import io.stepfunc.dnp3.OutstationServer;
import io.stepfunc.dnp3.RestartDelay;
import io.stepfunc.dnp3.Runtime;
import io.stepfunc.dnp3.RuntimeConfig;
import io.stepfunc.dnp3.Timestamp;
import io.stepfunc.dnp3.UpdateOptions;
import io.stepfunc.dnp3.WriteTimeResult;
import org.joou.UByte;
import org.joou.UShort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DNP3 主动采集器的门户测试：进程内起一个真实 DNP3 从站（stepfunc outstation，TCP 监听
 * 127.0.0.1 随机端口），由采集器走真实链路层/应用层报文读 Class 0。
 *
 * <p>覆盖：按点位配置筛选输出（binary[0]、analog[2]）、不配点位时输出全部点、非法点位 fail-fast。
 * 从站的 {@code OutstationApplication} / {@code OutstationInformation} / {@code ControlHandler}
 * 三个回调接口用动态代理按返回类型给默认值——它们是「设备侧行为」，本模块不消费命令，
 * 只有 {@code getApplicationIin()} 会在读取时被调用。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class Dnp3ActiveCollectorPortalTest {

    private static Runtime runtime;

    private static OutstationServer server;

    private static Outstation outstation;

    private static int port;

    @BeforeAll
    static void startOutstation() {
        port = freePort();
        runtime = new Runtime(new RuntimeConfig());
        server = OutstationServer.createTcpServer(runtime, LinkErrorMode.DISCARD, "127.0.0.1:" + port);
        OutstationConfig config = new OutstationConfig(
                UShort.valueOf(Dnp3Setting.DEFAULT_OUTSTATION_ADDRESS),
                UShort.valueOf(Dnp3Setting.DEFAULT_MASTER_ADDRESS),
                new EventBufferConfig(UShort.valueOf(10), UShort.valueOf(10), UShort.valueOf(10),
                        UShort.valueOf(10), UShort.valueOf(10), UShort.valueOf(10),
                        UShort.valueOf(10), UShort.valueOf(10)))
                .withFeatures(new OutstationFeatures()
                        .withSelfAddress(true)
                        .withBroadcast(true)
                        .withUnsolicited(false)
                        .withRespondToAnyMaster(true));
        outstation = server.addOutstation(config,
                noop(OutstationApplication.class),
                noop(OutstationInformation.class),
                noop(ControlHandler.class),
                state -> {
                    // 连接状态变化无需处理
                },
                AddressFilter.any());
        server.bind();
        outstation.transaction(Dnp3ActiveCollectorPortalTest::seed);
    }

    @AfterAll
    static void stopOutstation() {
        if (server != null) {
            server.shutdown();
        }
        if (runtime != null) {
            runtime.shutdown();
        }
    }

    @Test
    void collectsConfiguredPoints() {
        List<DataEnvelope> received = new ArrayList<>();
        Dnp3ActiveCollector collector = collector(received, true);
        try {
            collector.start(0);
            awaitEvents(received, 2, 25_000L);
            Map<String, Map<String, Object>> byName = indexByName(received);
            assertEquals(true, byName.get("总开关").get("value"));
            assertEquals("binary", byName.get("总开关").get("type"));
            assertEquals(220.5d, byName.get("母线电压").get("value"));
            assertEquals("analog", byName.get("母线电压").get("type"));
            assertTrue(((Number) collector.getStatus().get("delivered")).longValue() >= 2L);
        } finally {
            collector.stop();
        }
    }

    @Test
    void emitsAllPointsWhenNoPointsConfigured() {
        List<DataEnvelope> received = new ArrayList<>();
        Dnp3ActiveCollector collector = collector(received, false);
        try {
            collector.start(0);
            awaitEvents(received, 4, 25_000L);
            Map<String, Map<String, Object>> byName = indexByName(received);
            assertEquals(true, byName.get("binary[0]").get("value"));
            assertEquals(220.5d, byName.get("analog[2]").get("value"));
        } finally {
            collector.stop();
        }
    }

    @Test
    void rejectsUnknownPointType() {
        Map<String, Object> config = baseConfig();
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("name", "坏点");
        point.put("type", "temperature");
        point.put("index", 1);
        config.put("points", List.of(point));
        Dnp3ActiveCollector collector = new Dnp3ActiveCollector();
        collector.configure(config);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> collector.start(0));
        assertTrue(error.getMessage().contains("type"));
        assertTrue(!collector.isRunning());
    }

    private static void seed(Database database) {
        database.addBinaryInput(UShort.valueOf(0), EventClass.NONE, new BinaryInputConfig());
        database.addBinaryInput(UShort.valueOf(1), EventClass.NONE, new BinaryInputConfig());
        // 模拟量按 32 位浮点静态变体（GROUP30_VAR5）提供，缺省变体会按整数截断小数
        AnalogInputConfig analogConfig = new AnalogInputConfig()
                .withStaticVariation(io.stepfunc.dnp3.StaticAnalogInputVariation.GROUP30_VAR5);
        database.addAnalogInput(UShort.valueOf(2), EventClass.NONE, analogConfig);
        database.updateBinaryInput2(new BinaryInput(UShort.valueOf(0), true,
                new Flags(UByte.valueOf(1)), Timestamp.invalidTimestamp()), UpdateOptions.noEvent());
        database.updateBinaryInput2(new BinaryInput(UShort.valueOf(1), false,
                new Flags(UByte.valueOf(1)), Timestamp.invalidTimestamp()), UpdateOptions.noEvent());
        database.updateAnalogInput2(new AnalogInput(UShort.valueOf(2), 220.5d,
                new Flags(UByte.valueOf(1)), Timestamp.invalidTimestamp()), UpdateOptions.noEvent());
        database.addAnalogInput(UShort.valueOf(3), EventClass.NONE, analogConfig);
        database.updateAnalogInput2(new AnalogInput(UShort.valueOf(3), 50.0d,
                new Flags(UByte.valueOf(1)), Timestamp.invalidTimestamp()), UpdateOptions.noEvent());
    }

    private static Dnp3ActiveCollector collector(List<DataEnvelope> received, boolean withPoints) {
        Map<String, Object> config = baseConfig();
        if (withPoints) {
            Map<String, Object> binary = new LinkedHashMap<>();
            binary.put("name", "总开关");
            binary.put("type", "binary");
            binary.put("index", 0);
            Map<String, Object> analog = new LinkedHashMap<>();
            analog.put("name", "母线电压");
            analog.put("type", "analog");
            analog.put("index", 2);
            config.put("points", List.of(binary, analog));
        }
        Dnp3ActiveCollector collector = new Dnp3ActiveCollector();
        collector.configure(config);
        collector.registerMapping("dnp3-line1", "pipe-dnp3");
        collector.setHandler((pipelineId, envelope) -> {
            synchronized (received) {
                received.add(envelope);
            }
        });
        return collector;
    }

    private static Map<String, Object> baseConfig() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        config.put("port", port);
        config.put("masterAddress", Dnp3Setting.DEFAULT_MASTER_ADDRESS);
        config.put("outstationAddress", Dnp3Setting.DEFAULT_OUTSTATION_ADDRESS);
        config.put("timeout", 10_000);
        config.put("interval", 400);
        config.put("source", "dnp3-line1");
        return config;
    }

    private static Map<String, Map<String, Object>> indexByName(List<DataEnvelope> received) {
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        synchronized (received) {
            for (DataEnvelope envelope : received) {
                Object name = envelope.getParsed().get("point");
                if (name != null) {
                    byName.putIfAbsent(String.valueOf(name), envelope.getParsed());
                }
            }
        }
        return byName;
    }

    private static void awaitEvents(List<DataEnvelope> received, int expected, long budgetMillis) {
        long deadline = System.currentTimeMillis() + budgetMillis;
        while (System.currentTimeMillis() < deadline) {
            synchronized (received) {
                if (received.size() >= expected) {
                    return;
                }
            }
            sleep(100L);
        }
        int actual;
        synchronized (received) {
            actual = received.size();
        }
        assertTrue(actual >= expected, "等待 " + expected + " 条事件超时，实际 " + actual);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (Exception e) {
            throw new IllegalStateException("无法分配测试端口", e);
        }
    }

    /**
     * 给设备侧回调接口生成默认实现：本模块不发控制命令，只有 IIN 与处理延时会被读。
     *
     * @param type 回调接口
     * @param <T>  类型
     * @return 代理实例
     */
    @SuppressWarnings("unchecked")
    private static <T> T noop(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Class<?> returnType = method.getReturnType();
            if (returnType == void.class) {
                return null;
            }
            if ("getApplicationIin".equals(method.getName())) {
                return new io.stepfunc.dnp3.ApplicationIin();
            }
            if ("getProcessingDelayMs".equals(method.getName())) {
                return UShort.valueOf(0);
            }
            if (returnType == boolean.class) {
                return false;
            }
            if (returnType == CommandStatus.class) {
                return CommandStatus.NOT_SUPPORTED;
            }
            if (returnType == RestartDelay.class) {
                return RestartDelay.notSupported();
            }
            if (returnType == WriteTimeResult.class) {
                return WriteTimeResult.NOT_SUPPORTED;
            }
            if (returnType == FreezeResult.class) {
                return FreezeResult.NOT_SUPPORTED;
            }
            if (returnType == UShort.class) {
                return UShort.valueOf(0);
            }
            return null;
        });
    }
}
