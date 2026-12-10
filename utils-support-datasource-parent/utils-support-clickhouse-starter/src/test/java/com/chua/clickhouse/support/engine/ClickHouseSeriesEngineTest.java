package com.chua.clickhouse.support.engine;

import com.chua.common.support.lang.datasource.series.SeriesEngine;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ClickHouseSeriesEngine} 门户测试：SPI 构造降级、URL 解析、入参校验与生命周期。
 *
 * <p>本机没有 ClickHouse 服务端，<b>读写链路属「未实测」</b>；本测试只断言不需要后端的
 * 确定性行为（构造降级、URL 解析、入参校验、关闭语义、SPI 索引可达）。为避免测试期
 * 误起真实连接池，一律用「未配置 url」的引擎实例验证契约分支。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ClickHouseSeriesEngineTest {

    /**
     * SPI 构造路径：engine 标识正确；url 未配置时不可用但不抛异常。
     */
    @Test
    void spiConstructionWithoutUrlDegradesToUnavailable() {
        ClickHouseSeriesEngine engine = new ClickHouseSeriesEngine(new Properties());
        assertEquals("clickhouse", engine.engine());
        assertFalse(engine.isAvailable());
        // 未配置 url：metrics 按契约返回空（不抛），purge 返回 0（不支持）
        assertTrue(engine.metrics("ms_monitor_metric_cpu", 1L).isEmpty());
        assertEquals(0, engine.purge("ms_monitor_metric_cpu", null, null, 0L));
        engine.close();
        engine.close();
        assertFalse(engine.isAvailable());
    }

    /**
     * 空构造（null Properties）同样降级为不可用，不产生 NPE。
     */
    @Test
    void nullPropertiesDegradesWithoutNpe() {
        ClickHouseSeriesEngine engine = new ClickHouseSeriesEngine((Properties) null);
        assertFalse(engine.isAvailable());
        assertTrue(engine.series("ms_monitor_metric_cpu", 1L, "cpu_usage", 1, "5m").isEmpty());
        engine.close();
    }

    /**
     * URL 解析：JDBC 完整格式取 host/port/db。
     */
    @Test
    void parseJdbcUrlFull() {
        String[] parsed = ClickHouseSeriesEngine.parseJdbcUrl(
                "jdbc:clickhouse://10.0.0.1:9000/monitor", null);
        assertEquals("10.0.0.1", parsed[0]);
        assertEquals("9000", parsed[1]);
        assertEquals("monitor", parsed[2]);
    }

    /**
     * URL 解析：HTTP 简化格式回落 database 参数，再回落 default；端口缺省 8123。
     */
    @Test
    void parseHttpUrlFallbackDatabaseAndPort() {
        String[] parsed = ClickHouseSeriesEngine.parseJdbcUrl("http://127.0.0.1:8123", "monitor");
        assertEquals("127.0.0.1", parsed[0]);
        assertEquals("8123", parsed[1]);
        assertEquals("monitor", parsed[2]);

        String[] noDb = ClickHouseSeriesEngine.parseJdbcUrl("http://127.0.0.1", null);
        assertEquals("8123", noDb[1]);
        assertEquals("default", noDb[2]);
    }

    /**
     * URL 解析：查询参数裁剪，db 取路径优先于 database 参数。
     */
    @Test
    void parseUrlTrimsQueryAndPrefersPathDatabase() {
        String[] parsed = ClickHouseSeriesEngine.parseJdbcUrl(
                "jdbc:clickhouse://ch.internal:8123/metrics?socket_timeout=30", "ignored");
        assertEquals("ch.internal", parsed[0]);
        assertEquals("8123", parsed[1]);
        assertEquals("metrics", parsed[2]);
    }

    /**
     * 写入/查询入参校验先于触库：非法标识符、负数 hours 直接拒绝。
     */
    @Test
    void invalidArgumentsRejectedBeforeBackend() {
        ClickHouseSeriesEngine engine = new ClickHouseSeriesEngine((Properties) null);
        assertThrows(IllegalArgumentException.class,
                () -> engine.writePoint("bad-table;DROP", 1L, "cpu_usage", 1.0, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> engine.writePoint(null, 1L, "cpu_usage", 1.0, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> engine.series("ms_monitor_metric_cpu", 1L, "cpu_usage", 0, "5m"));
        assertThrows(IllegalArgumentException.class,
                () -> engine.metrics("bad table", 1L));
        engine.close();
    }

    /**
     * 关闭后 isAvailable 必须为 false：写路径抛出、读路径返回空。
     */
    @Test
    void closedEngineRejectsWritesAndEmptiesReads() {
        ClickHouseSeriesEngine engine = new ClickHouseSeriesEngine((Properties) null);
        engine.close();
        assertFalse(engine.isAvailable());
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("ms_monitor_metric_cpu", 1L, "cpu_usage", 1.0, 0L));
        assertTrue(engine.series("ms_monitor_metric_cpu", 1L, "cpu_usage", 1, "5m").isEmpty());
    }

    /**
     * 窗口换算契约（全实现共享）：5m/30s/1h 与非法回退 5 分钟。
     */
    @Test
    void windowMillisSharedContract() {
        assertEquals(300_000L, SeriesEngine.windowMillis("5m"));
        assertEquals(30_000L, SeriesEngine.windowMillis("30s"));
        assertEquals(3_600_000L, SeriesEngine.windowMillis("1h"));
        assertEquals(300_000L, SeriesEngine.windowMillis("bogus"));
    }

    /**
     * SPI 索引可达性：注册文件必须登记 clickhouse 别名，否则运行期静默不可发现。
     */
    @Test
    void spiIndexRegistersClickhouse() throws Exception {
        try (var in = ClickHouseSeriesEngine.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine")) {
            assertNotNull(in, "SPI 索引缺失：clickhouse 实现将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("clickhouse=com.chua.clickhouse.support.engine.ClickHouseSeriesEngine"),
                    "SPI 索引必须登记 clickhouse 别名");
        }
    }

    /**
     * 多指标唯一性约束：不可用引擎在 metrics 为空时 series(null metric) 返回空而非抛错，
     * 可用引擎才可能因多指标抛异常——此处仅断言空数据路径的稳定语义。
     */
    @Test
    void seriesWithNullMetricOnUnavailableReturnsEmpty() {
        ClickHouseSeriesEngine engine = new ClickHouseSeriesEngine((Properties) null);
        List<List<Object>> result = engine.series("ms_monitor_metric_cpu", 1L, null, 1, "5m");
        assertTrue(result.isEmpty());
        engine.close();
    }
}