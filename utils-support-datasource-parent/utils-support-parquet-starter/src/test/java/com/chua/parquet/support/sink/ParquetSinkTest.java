package com.chua.parquet.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import org.apache.avro.generic.GenericRecord;
import org.apache.parquet.avro.AvroParquetReader;
import org.apache.parquet.hadoop.ParquetReader;
import org.apache.parquet.io.LocalInputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ParquetSink} 门户测试：用真实临时目录自证「管线数据 → parquet part 文件」。
 *
 * <p>门户口径：只经 {@code DataSink} 契约使用（start / write / stop / getDataSource），
 * 断言落在「文件真的落盘、payload 是完整 JSON、分桶与滚动符合配置」上。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ParquetSinkTest {

    /**
     * 未配置目录：写入必须显式失败，不谎报成功。
     */
    @Test
    void writeWithoutDirFails() {
        ParquetSink sink = new ParquetSink();
        assertFalse(sink.write(envelope("cpu", 1.0, "metric_cpu"), Map.of()));
        assertEquals("parquet", sink.type());
        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
    }

    /**
     * 基本落盘：start → write → flushAll 后文件存在，payload 是完整 JSON。
     */
    @Test
    void writePersistsPayloadAsJson(@TempDir Path temp) throws Exception {
        ParquetSink sink = new ParquetSink();
        sink.withDir(temp.toString());
        sink.start();
        assertTrue(sink.write(envelope("cpu", 25.5, "metric_cpu"), Map.of()));
        assertEquals(1, sink.pendingBuckets(), "未达阈值时应留在缓冲");
        assertEquals(1, sink.flushAll());

        File bucketDir = new File(temp.toFile(), "metric_cpu");
        File part = firstPart(bucketDir);
        assertTrue(part != null, "必须落出 part 文件");
        List<String> payloads = payloads(part);
        assertEquals(1, payloads.size());
        assertTrue(payloads.get(0).contains("\"cpu\""), "payload 必须是业务 Map 的 JSON，实际 " + payloads.get(0));
        assertTrue(payloads.get(0).contains("25.5"));
        sink.stop();
    }

    /**
     * roll-rows=1：每条数据立即落一片，两片互不覆盖。
     */
    @Test
    void rollRowsFlushesImmediately(@TempDir Path temp) throws Exception {
        ParquetSink sink = new ParquetSink();
        sink.withDir(temp.toString());
        sink.withRollRows(1);
        sink.start();
        assertTrue(sink.write(envelope("cpu", 1.0, "metric_cpu"), Map.of()));
        assertTrue(sink.write(envelope("cpu", 2.0, "metric_cpu"), Map.of()));
        assertEquals(2, partCount(new File(temp.toFile(), "metric_cpu")), "每行一个 part 文件");
        assertEquals(0, sink.pendingBuckets(), "达到阈值必须清空缓冲");
        sink.stop();
    }

    /**
     * 分桶：默认按 topics 首个分桶，bucket=none 全落 default。
     */
    @Test
    void bucketModeControlsDirectory(@TempDir Path temp) {
        ParquetSink sink = new ParquetSink();
        sink.withDir(temp.toString());
        sink.withRollRows(1);
        sink.start();
        sink.write(envelope("x", 1.0, "topic_a"), Map.of());
        sink.write(envelope("x", 2.0, "topic_b"), Map.of());
        assertTrue(new File(temp.toFile(), "topic_a").isDirectory());
        assertTrue(new File(temp.toFile(), "topic_b").isDirectory());

        sink.write(envelope("x", 3.0, "topic_a"), Map.of("bucket", "none"));
        assertTrue(new File(temp.toFile(), "default").isDirectory(), "bucket=none 必须落 default");
        sink.stop();
    }

    /**
     * 非法 topic 不允许穿越目录，落 default。
     */
    @Test
    void unsafeTopicFallsBackToDefaultBucket(@TempDir Path temp) {
        ParquetSink sink = new ParquetSink();
        sink.withDir(temp.toString());
        sink.withRollRows(1);
        sink.start();
        sink.write(envelope("x", 1.0, "../../etc"), Map.of());
        assertTrue(new File(temp.toFile(), "default").isDirectory(), "非法 topic 必须回落 default");
        assertFalse(new File(temp.toFile().getParentFile(), "etc").exists(), "不得写到父目录");
        sink.stop();
    }

    /**
     * stop 必须把剩余缓冲刷盘，不丢最后一批。
     */
    @Test
    void stopFlushesPendingBuffer(@TempDir Path temp) {
        ParquetSink sink = new ParquetSink();
        sink.withDir(temp.toString());
        sink.start();
        sink.write(envelope("cpu", 1.0, "metric_cpu"), Map.of());
        assertEquals(0, partCount(new File(temp.toFile(), "metric_cpu")));
        sink.stop();
        assertEquals(1, partCount(new File(temp.toFile(), "metric_cpu")), "stop 必须刷盘");
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersParquetSink() throws Exception {
        try (var in = ParquetSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：parquet sink 将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("parquet=com.chua.parquet.support.sink.ParquetSink"),
                    "SPI 索引必须登记 parquet 别名");
        }
    }

    /**
     * 构造数据信封。
     */
    private static DataEnvelope envelope(String metric, double value, String topic) {
        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put(metric, value);
        parsed.put("host", "node-1");
        DataEnvelope envelope = new DataEnvelope(parsed);
        envelope.setPipelineId("pipe-1");
        envelope.setTopics(Set.of(topic));
        envelope.setTimestamp(System.currentTimeMillis());
        return envelope;
    }

    /**
     * 取桶目录下第一个 part 文件。
     */
    private static File firstPart(File bucketDir) {
        File[] days = bucketDir.listFiles(File::isDirectory);
        if (days == null) {
            return null;
        }
        for (File day : days) {
            File[] parts = day.listFiles(f -> f.getName().startsWith("part-") && f.getName().endsWith(".parquet"));
            if (parts != null && parts.length > 0) {
                return parts[0];
            }
        }
        return null;
    }

    /**
     * 读回 part 文件里的 payload。
     */
    private static List<String> payloads(File part) throws Exception {
        List<String> out = new ArrayList<>();
        try (ParquetReader<GenericRecord> reader =
                     AvroParquetReader.<GenericRecord>builder(new LocalInputFile(part.toPath())).build()) {
            GenericRecord record;
            while ((record = reader.read()) != null) {
                out.add(String.valueOf(record.get("payload")));
            }
        }
        return out;
    }

    /**
     * 统计桶目录下（跨日期分区）的 part 文件数。
     */
    private static int partCount(File bucketDir) {
        File[] days = bucketDir.listFiles(File::isDirectory);
        if (days == null) {
            return 0;
        }
        int count = 0;
        for (File day : days) {
            File[] parts = day.listFiles(f -> f.getName().startsWith("part-") && f.getName().endsWith(".parquet"));
            count += parts == null ? 0 : parts.length;
        }
        return count;
    }
}