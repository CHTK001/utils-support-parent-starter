package com.chua.parquet.support.engine;

import com.chua.common.support.lang.datasource.series.SeriesEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ParquetSeriesEngine} 门户测试：用真实临时目录的 part 文件自证时序读写。
 *
 * <p>门户口径：只经 {@link SeriesEngine} 契约使用（writePoint / metrics / series / purge），
 * 断言落在「写进去能查到、窗口聚合结果正确、清理后不再出现、重新打开仍可读」这些业务结论上。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ParquetSeriesEngineTest {

    /**
     * 未配置目录：不可用但读路径返回空、写路径显式拒绝。
     */
    @Test
    void withoutDirDegradesToUnavailable() {
        ParquetSeriesEngine engine = new ParquetSeriesEngine(new Properties());
        assertEquals("parquet", engine.engine());
        assertFalse(engine.isAvailable());
        assertTrue(engine.metrics("metric_cpu", 1L).isEmpty());
        assertTrue(engine.series("metric_cpu", 1L, "cpu", 1, "1m").isEmpty());
        assertEquals(0, engine.purge("metric_cpu", null, null, 0L));
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("metric_cpu", 1L, "cpu", 1.0, System.currentTimeMillis()));
        engine.close();
    }

    /**
     * 写入 → 曲线：3 个点按 1s 窗口各成一段，顺序与数值正确。
     */
    @Test
    void writePointsAndQueryCurve(@TempDir Path temp) {
        long now = System.currentTimeMillis();
        try (ParquetSeriesEngine engine = new ParquetSeriesEngine(temp.toString(), null, null)) {
            assertTrue(engine.isAvailable());
            engine.writePoint("metric_cpu", 1L, "cpu", 10.0, now - 2_500);
            engine.writePoint("metric_cpu", 1L, "cpu", 20.0, now - 1_500);
            engine.writePoint("metric_cpu", 1L, "cpu", 30.0, now - 500);

            List<List<Object>> curve = engine.series("metric_cpu", 1L, "cpu", 1, "1s");
            assertEquals(3, curve.size(), "3 个点落在 3 个 1s 窗口，实际 " + curve);
            assertEquals(10.0, curve.get(0).get(1));
            assertEquals(30.0, curve.get(2).get(1));
            assertTrue(((Number) curve.get(0).get(0)).longValue()
                    < ((Number) curve.get(2).get(0)).longValue(), "曲线必须按时间升序");
        }
    }

    /**
     * 窗口聚合：同一窗口内多点取均值。
     */
    @Test
    void sameWindowAveragesPoints(@TempDir Path temp) {
        long base = System.currentTimeMillis() - 60_000;
        try (ParquetSeriesEngine engine = new ParquetSeriesEngine(temp.toString(), null, null)) {
            engine.writePoint("metric_mem", 2L, "mem", 10.0, base);
            engine.writePoint("metric_mem", 2L, "mem", 30.0, base + 10);
            List<List<Object>> curve = engine.series("metric_mem", 2L, "mem", 1, "1m");
            assertEquals(1, curve.size(), "同一分钟内的两个点应合成一段，实际 " + curve);
            assertEquals(20.0, curve.get(0).get(1), "均值必须是 (10+30)/2");
        }
    }

    /**
     * 指标发现：按 target/monitor 去重排序；多指标时未给 metricName 必须报错。
     */
    @Test
    void metricsDiscoveryAndAmbiguity(@TempDir Path temp) {
        long now = System.currentTimeMillis();
        try (ParquetSeriesEngine engine = new ParquetSeriesEngine(temp.toString(), null, null)) {
            engine.writePoint("metric_host", 1L, "cpu", 1.0, now);
            engine.writePoint("metric_host", 1L, "mem", 2.0, now);
            engine.writePoint("metric_host", 9L, "disk", 3.0, now);

            assertEquals(List.of("cpu", "mem"), engine.metrics("metric_host", 1L));
            assertEquals(List.of("cpu", "disk", "mem"), engine.metrics("metric_host", null),
                    "monitorId 为 null 时列出该 target 下全部指标");

            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> engine.series("metric_host", 1L, null, 1, "1m"));
            assertTrue(error.getMessage().contains("cpu") && error.getMessage().contains("mem"),
                    "多指标必须列出候选，实际 " + error.getMessage());
        }
    }

    /**
     * 保留期清理：删除截止点之前的行，返回真实删除数，清理后曲线不再包含旧点。
     */
    @Test
    void purgeRemovesOldPointsOnly(@TempDir Path temp) {
        long now = System.currentTimeMillis();
        long oldTs = now - 10L * 24 * 3600_000L;
        try (ParquetSeriesEngine engine = new ParquetSeriesEngine(temp.toString(), null, null)) {
            engine.writePoint("metric_cpu", 1L, "cpu", 1.0, oldTs);
            engine.writePoint("metric_cpu", 1L, "cpu", 2.0, oldTs + 1_000);
            engine.writePoint("metric_cpu", 1L, "cpu", 3.0, now - 1_000);

            int removed = engine.purge("metric_cpu", 1L, null, now - 24 * 3600_000L);
            assertEquals(2, removed, "必须只删除两条过期点");
            List<List<Object>> curve = engine.series("metric_cpu", 1L, "cpu", 24, "1h");
            assertEquals(1, curve.size(), "清理后仅剩最新一条，实际 " + curve);
            assertEquals(3.0, curve.get(0).get(1));
        }
    }

    /**
     * part 滚动：rollSize=2 时每 2 行落一个文件；缓冲行仍可查，close 后全量落盘。
     */
    @Test
    void rollSizeCreatesPartFilesAndKeepsBufferVisible(@TempDir Path temp) {
        long now = System.currentTimeMillis();
        ParquetSeriesEngine engine = new ParquetSeriesEngine(temp.toString(), null, "2");
        engine.writePoint("metric_cpu", 1L, "cpu", 1.0, now - 3_000);
        engine.writePoint("metric_cpu", 1L, "cpu", 2.0, now - 2_000);
        engine.writePoint("metric_cpu", 1L, "cpu", 3.0, now - 1_000);

        assertEquals(1, partFiles(temp), "前两行应已滚出一个 part 文件，第三行仍在缓冲");
        assertEquals(3, engine.series("metric_cpu", 1L, "cpu", 1, "1s").size(),
                "缓冲行必须参与查询，否则写入后立刻查会看到假空");
        engine.close();
        assertEquals(2, partFiles(temp), "close 必须把缓冲刷盘");
    }

    /**
     * 持久化：关闭后重新构造引擎，仍能读回文件中的数据。
     */
    @Test
    void dataSurvivesEngineRecreation(@TempDir Path temp) {
        long now = System.currentTimeMillis();
        ParquetSeriesEngine first = new ParquetSeriesEngine(temp.toString(), null, null);
        first.writePoint("metric_cpu", 1L, "cpu", 42.0, now - 1_000);
        first.close();

        try (ParquetSeriesEngine second = new ParquetSeriesEngine(temp.toString(), null, null)) {
            List<List<Object>> curve = second.series("metric_cpu", 1L, "cpu", 1, "1s");
            assertEquals(1, curve.size(), "重新打开必须读回已落盘数据");
            assertEquals(42.0, curve.get(0).get(1));
        }
    }

    /**
     * 非法 target 拒绝（防目录穿越）。
     */
    @Test
    void rejectsUnsafeTargetNames(@TempDir Path temp) {
        try (ParquetSeriesEngine engine = new ParquetSeriesEngine(temp.toString(), null, null)) {
            assertThrows(IllegalArgumentException.class,
                    () -> engine.writePoint("../escape", 1L, "cpu", 1.0, System.currentTimeMillis()));
            assertThrows(IllegalArgumentException.class,
                    () -> engine.metrics("a/b", 1L));
        }
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersParquet() throws Exception {
        try (var in = ParquetSeriesEngine.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine")) {
            assertTrue(in != null, "SPI 索引缺失：parquet 时序引擎将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("parquet=com.chua.parquet.support.engine.ParquetSeriesEngine"),
                    "SPI 索引必须登记 parquet 别名");
        }
    }

    /**
     * 统计 target 目录下的 part 文件数。
     */
    private static long partFiles(Path temp) {
        File[] dirs = temp.toFile().listFiles(File::isDirectory);
        if (dirs == null) {
            return 0;
        }
        long count = 0;
        for (File dir : dirs) {
            File[] files = dir.listFiles(f -> f.isFile() && f.getName().startsWith("part-")
                    && f.getName().endsWith(".parquet"));
            count += files == null ? 0 : files.length;
        }
        return count;
    }
}