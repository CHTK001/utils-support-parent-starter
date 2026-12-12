package com.chua.datalake.support.sink;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.AccessSink;
import com.chua.datalake.support.spi.sink.DataSink;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DataSink} 门户测试：四个内置 Sink 的真实投递语义。
 *
 * <p>门户入口 = SPI 按名取实现（log/statistic/realtime/jdbc）后
 * {@code start/write/stop}。断言落在业务结论上：注册表、四实现的类型标识与
 * 数据源口径（访问型为 null、存储型未配目标时也为 null 且写入显式失败）、
 * LogSink 正常与空信封、StatisticSink 按管线计数与清零、RealTimeSink 无通道时
 * 显式失败（不得静默丢弃）、JdbcSink 未配目标/空数据/空信封三路拒绝。</p>
 *
 * <p>注：JdbcSink 真实落库需宿主 DataSource 注入（实例级或 config 级），
 * 本类只断言未配口径；RealTimeSink 真实投递需 RealTimeChannel 在册，
 * 本机无通道时只断言显式失败口径。</p>
 */
class DataSinkTest {

    private static DataEnvelope envelope(String pipelineId, Map<String, Object> parsed) {
        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(parsed));
        envelope.setPipelineId(pipelineId);
        return envelope;
    }

    private static DataSink sink(String name) {
        DataSink sink = ServiceProvider.of(DataSink.class).getExtension(name);
        assertNotNull(sink, name + " 必须能 SPI 取到实现");
        return sink;
    }

    @Test
    void builtinSinksAreRegistered() {
        Set<String> names = ServiceProvider.of(DataSink.class).getExtensions();
        for (String name : new String[]{"LOG", "STATISTIC", "REALTIME", "JDBC"}) {
            assertTrue(names.contains(name), "注册表必须含 " + name + "，实际 " + names);
        }
        assertEquals(LogSink.class, sink("log").getClass());
        assertEquals(StatisticSink.class, sink("statistic").getClass());
        assertEquals(RealTimeSink.class, sink("realtime").getClass());
        assertEquals(JdbcSink.class, sink("jdbc").getClass());
        assertEquals("log", sink("log").type());
        assertEquals("statistic", sink("statistic").type());
        assertEquals("realtime", sink("realtime").type());
        assertEquals("jdbc", sink("jdbc").type());
        assertTrue(sink("log") instanceof AccessSink, "LogSink 必须是访问型 Sink");
        assertTrue(sink("statistic") instanceof AccessSink, "StatisticSink 必须是访问型 Sink");
        assertTrue(sink("realtime") instanceof AccessSink, "RealTimeSink 必须是访问型 Sink");
        assertNull(ServiceProvider.of(DataSink.class).getExtension("no-such-sink"),
                "未知实现必须返回 null");
    }

    @Test
    void logSinkAcceptsEnvelopeAndRejectsNull() {
        DataSink log = sink("log");
        assertNull(log.getDataSource(), "访问型 Sink 的 getDataSource 必须为 null");
        log.start();
        try {
            assertTrue(log.write(envelope("p1", Map.of("a", 1)), Map.of()),
                    "正常信封必须写入成功");
            assertFalse(log.write(null, Map.of()), "空信封必须显式失败");
        } finally {
            log.stop();
        }
    }

    @Test
    void statisticSinkCountsPerPipelineAndResets() {
        StatisticSink statistic = (StatisticSink) sink("statistic");
        assertNull(statistic.getDataSource(), "访问型 Sink 的 getDataSource 必须为 null");
        statistic.start();
        try {
            assertTrue(statistic.write(envelope("p1", Map.of("a", 1)), Map.of()));
            assertTrue(statistic.write(envelope("p1", Map.of("a", 2)), Map.of()));
            assertTrue(statistic.write(envelope("p2", Map.of("a", 3)), Map.of()));
            assertEquals(3, statistic.total(), "总数必须含三条");
            assertEquals(2, statistic.countOf("p1"), "p1 必须计 2 条");
            assertEquals(1, statistic.countOf("p2"), "p2 必须计 1 条");
            assertEquals(0, statistic.countOf("nope"), "未见管线计数必须为 0");
            assertFalse(statistic.write(null, Map.of()), "空信封必须显式失败且不计数");
            assertEquals(3, statistic.total(), "空信封不得增加总数");
            statistic.reset();
            assertEquals(0, statistic.total(), "reset 后总数必须清零");
            assertEquals(0, statistic.countOf("p1"), "reset 后单管线计数必须清零");
        } finally {
            statistic.stop();
        }
    }

    @Test
    void jdbcSinkWithoutTargetFailsExplicitly() {
        DataSink jdbc = sink("jdbc");
        assertNull(jdbc.getDataSource(), "未注入实例级数据源时 getDataSource 必须为 null");
        assertFalse(jdbc.write(envelope("p1", Map.of("a", 1)), Map.of()),
                "表格与数据源任一缺失时必须显式失败，不得谎报落库成功");
        assertFalse(jdbc.write(null, Map.of()), "空信封必须显式失败");
        assertFalse(jdbc.write(envelope("p1", Map.of()), Map.of()), "空数据必须显式失败");
    }

    @Test
    void realtimeSinkWithoutChannelFailsExplicitly() {
        DataSink realtime = sink("realtime");
        assertNull(realtime.getDataSource(), "访问型 Sink 的 getDataSource 必须为 null");
        realtime.start();
        try {
            // 本机无 RealTimeChannel 在册时 write 必须返回 false（由管线记 SINK_FAIL），不得静默丢弃
            assertFalse(realtime.write(envelope("p1", Map.of("a", 1)), Map.of()),
                    "无可用通道时必须显式失败");
            assertFalse(realtime.write(null, Map.of()), "空信封必须显式失败");
        } finally {
            realtime.stop();
        }
    }
}
