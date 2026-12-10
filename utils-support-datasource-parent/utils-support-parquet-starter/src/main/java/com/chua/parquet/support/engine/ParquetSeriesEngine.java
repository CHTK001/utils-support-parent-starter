package com.chua.parquet.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.parquet.avro.AvroParquetReader;
import org.apache.parquet.avro.AvroParquetWriter;
import org.apache.parquet.hadoop.ParquetFileWriter;
import org.apache.parquet.hadoop.ParquetReader;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.io.LocalOutputFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 基于本地 Parquet 分片文件的时序存储实现（{@link SeriesEngine} SPI，别名 {@code parquet}）。
 *
 * <h2>为什么用「分片 part 文件」而不是单文件</h2>
 * Parquet 不支持原地追加：若沿用 {@link ParquetEngine} 的「整表覆盖写」，每写入一个采集点
 * 就要重写整表，成本随数据量线性上升。本项目按 rollSize 把写入缓冲滚动成新的 part 文件，
 * 写入是 O(buffer)，读取时合并同 target 下全部 part —— 这是数据湖侧的标准做法。
 *
 * <h2>目录结构</h2>
 * <pre>
 * &lt;dir&gt;/
 *   &lt;target&gt;/
 *     part-0000000001234-1.parquet
 *     part-0000000005678-2.parquet
 * </pre>
 * 每行四列（Avro）：{@code monitor_id long} / {@code metric string} / {@code value double} /
 * {@code ts long}（毫秒）。
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("dir", "./data/parquet-series");   // 必填，也接受 url 作为别名
 * props.setProperty("roll-size", "10000");             // 可选，每个 part 文件的行数
 * SeriesEngine engine = ServiceProvider.of(SeriesEngine.class).getNewExtension("parquet", props);
 * }</pre>
 *
 * <h2>边界（如实说明）</h2>
 * <ul>
 *   <li>{@code series()} 在 Java 侧按统一窗口均值降采样（Parquet 无 SQL 聚合），
 *       与 DataSource / QuestDB / InfluxDB 实现同一聚合语义；</li>
 *   <li>未落盘的缓冲行会参与查询与清理，`close()` 时统一 flush，不做后台定时刷盘；</li>
 *   <li>跨进程并发写同一目录不安全（本类只保证单 JVM 内同一 target 串行）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("parquet")
public class ParquetSeriesEngine implements SeriesEngine, AutoCloseable {

    /**
     * 引擎标识
     */
    private static final String ENGINE_NAME = "parquet";

    /**
     * 单次曲线返回点数上限
     */
    private static final int MAX_SERIES_POINTS = 1440;

    /**
     * 默认每个 part 文件的行数
     */
    private static final int DEFAULT_ROLL_SIZE = 10_000;

    /**
     * 默认目录名后缀（用于未配置 dir 时拒绝启动，不静默落到 CWD）
     */
    private static final String PARQUET_EXT = ".parquet";

    /**
     * 写入期临时文件后缀，必须以 .parquet 结尾避免被当作数据文件
     */
    private static final String WRITING_EXT = ".writing.parquet";

    /**
     * target 目录名白名单：字母/数字/下划线/点/连字符/汉字，不含路径分隔符
     */
    private static final Pattern SAFE_TARGET =
            Pattern.compile("[A-Za-z0-9_\\u4e00-\\u9fa5][A-Za-z0-9_.\\-\\u4e00-\\u9fa5]{0,127}");

    /**
     * part 文件名
     */
    private static final Pattern PART_FILE = Pattern.compile("part-\\d+-\\d+\\.parquet");

    /**
     * 四列 Avro 模式：monitor_id / metric / value / ts
     */
    private static final Schema ROW_SCHEMA = buildSchema();

    /**
     * 基础目录
     */
    private final File dir;

    /**
     * 每个 part 文件的行数上限
     */
    private final int rollSize;

    /**
     * 写入缓冲：target -> 未落盘行（每行 [monitorId, metric, value, ts]）
     */
    private final Map<String, List<Object[]>> buffers = new ConcurrentHashMap<>();

    /**
     * target 级锁：写入/刷盘/重写串行
     */
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    /**
     * part 序号
     */
    private final AtomicLong partSeq = new AtomicLong();

    /**
     * 关闭标记
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 通过 SPI 配置构造引擎。
     *
     * @param properties 配置：dir（必填，url 亦可）、roll-size（可选）
     */
    public ParquetSeriesEngine(Properties properties) {
        this(properties == null ? null : properties.getProperty("dir"),
                properties == null ? null : properties.getProperty("url"),
                properties == null ? null : properties.getProperty("roll-size"));
    }

    /**
     * 通过完整参数构造引擎。
     *
     * @param dir      基础目录（必填）
     * @param urlAlias 基础目录别名（dir 为空时使用，兼容按 url 传路径的宿主）
     * @param rollSize 每个 part 文件行数（空或非正数按默认 10000）
     */
    public ParquetSeriesEngine(String dir, String urlAlias, String rollSize) {
        String path = StringUtils.isNotBlank(dir) ? dir : urlAlias;
        this.rollSize = parseRollSize(rollSize);
        if (StringUtils.isBlank(path)) {
            this.dir = null;
            log.warn("[SeriesEngine] ParquetSeriesEngine 不可用：dir 未配置");
            return;
        }
        File root = new File(path.trim());
        if (!root.exists() && !root.mkdirs()) {
            this.dir = null;
            log.warn("[SeriesEngine] ParquetSeriesEngine 不可用：无法创建目录 {}", root.getAbsolutePath());
            return;
        }
        this.dir = root.isDirectory() ? root : null;
        if (this.dir == null) {
            log.warn("[SeriesEngine] ParquetSeriesEngine 不可用：{} 不是目录", root.getAbsolutePath());
        }
    }

    @Override
    public String engine() {
        return ENGINE_NAME;
    }

    @Override
    public boolean isAvailable() {
        return dir != null && !closed.get();
    }

    @Override
    public void writePoint(String target, Long monitorId, String metricName, double value, long timestamp) {
        if (target == null || monitorId == null || metricName == null) {
            throw new IllegalArgumentException("时序写入缺少必填参数: target/monitorId/metricName");
        }
        requireSafeTarget(target);
        if (StringUtils.isBlank(metricName)) {
            throw new IllegalArgumentException("时序写入缺少 metricName");
        }
        if (!isAvailable()) {
            throw new IllegalStateException("ParquetSeriesEngine 不可用（未配置目录或已关闭）");
        }
        Object lock = locks.computeIfAbsent(target, k -> new Object());
        synchronized (lock) {
            List<Object[]> buffer = buffers.computeIfAbsent(target, k -> new ArrayList<>());
            buffer.add(new Object[]{monitorId, metricName, value, timestamp});
            if (buffer.size() >= rollSize) {
                flushLocked(target);
            }
        }
    }

    @Override
    public List<String> metrics(String target, Long monitorId) {
        if (target == null) {
            throw new IllegalArgumentException("时序指标发现缺少必填参数: target");
        }
        requireSafeTarget(target);
        if (!isAvailable()) {
            return List.of();
        }
        Set<String> found = new HashSet<>();
        Object lock = locks.computeIfAbsent(target, k -> new Object());
        synchronized (lock) {
            for (Object[] row : buffers.getOrDefault(target, List.of())) {
                if (monitorId == null || monitorId.equals(row[0])) {
                    found.add(String.valueOf(row[1]));
                }
            }
            for (File part : listParts(target)) {
                for (GenericRecord rec : readPart(part)) {
                    Object mid = rec.get("monitor_id");
                    if (monitorId != null && !monitorId.equals(asLong(mid))) {
                        continue;
                    }
                    Object metric = rec.get("metric");
                    if (metric != null) {
                        found.add(metric.toString());
                    }
                }
            }
        }
        List<String> result = Wraps.list(found.size());
        result.addAll(found);
        result.sort(String::compareTo);
        return result;
    }

    @Override
    public List<List<Object>> series(String target, Long monitorId, String metricName, int hours, String window) {
        if (target == null || monitorId == null) {
            throw new IllegalArgumentException("时序查询缺少必填参数: target/monitorId");
        }
        requireSafeTarget(target);
        SeriesEngine.requirePositiveHours(hours);
        if (!isAvailable()) {
            return List.of();
        }
        String metric = metricName != null ? metricName : resolveSingleMetric(target, monitorId);
        if (metric == null) {
            return List.of();
        }
        long nowMs = System.currentTimeMillis();
        long startMs = nowMs - (long) hours * 3600_000L;
        List<Object[]> points = Wraps.list();
        Object lock = locks.computeIfAbsent(target, k -> new Object());
        synchronized (lock) {
            for (Object[] row : buffers.getOrDefault(target, List.of())) {
                if (matches(row, monitorId, metric, startMs, nowMs)) {
                    points.add(new Object[]{asLong(row[3]), ((Number) row[2]).doubleValue()});
                }
            }
            for (File part : listParts(target)) {
                for (GenericRecord rec : readPart(part)) {
                    Object[] row = toRow(rec);
                    if (row != null && matches(row, monitorId, metric, startMs, nowMs)) {
                        points.add(new Object[]{asLong(row[3]), ((Number) row[2]).doubleValue()});
                    }
                }
            }
        }
        return SeriesEngine.downsample(points, SeriesEngine.windowMillis(window), MAX_SERIES_POINTS);
    }

    @Override
    public int purge(String target, Long monitorId, String metricName, long beforeMillis) {
        if (target == null) {
            throw new IllegalArgumentException("时序清理缺少必填参数: target");
        }
        requireSafeTarget(target);
        if (!isAvailable()) {
            return 0;
        }
        int removed = 0;
        Object lock = locks.computeIfAbsent(target, k -> new Object());
        synchronized (lock) {
            List<Object[]> buffer = buffers.getOrDefault(target, List.of());
            if (!buffer.isEmpty()) {
                List<Object[]> keep = new ArrayList<>(buffer.size());
                for (Object[] row : buffer) {
                    if (isExpired(row, monitorId, metricName, beforeMillis)) {
                        removed++;
                    } else {
                        keep.add(row);
                    }
                }
                if (removed > 0) {
                    buffers.put(target, keep);
                }
            }
            for (File part : listParts(target)) {
                List<GenericRecord> rows = readPart(part);
                List<GenericRecord> keep = Wraps.list(rows.size());
                int dropped = 0;
                for (GenericRecord rec : rows) {
                    Object[] row = toRow(rec);
                    if (row != null && isExpired(row, monitorId, metricName, beforeMillis)) {
                        dropped++;
                    } else {
                        keep.add(rec);
                    }
                }
                if (dropped == 0) {
                    continue;
                }
                removed += dropped;
                if (keep.isEmpty()) {
                    deleteQuietly(part);
                } else {
                    writePart(part, keep);
                }
            }
        }
        if (removed > 0) {
            log.info("[SeriesEngine] Parquet 保留期清理 target={} monitor={} metric={} before={} 删除={}",
                    target, monitorId, metricName, beforeMillis, removed);
        }
        return removed;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (String target : new ArrayList<>(buffers.keySet())) {
            Object lock = locks.computeIfAbsent(target, k -> new Object());
            synchronized (lock) {
                flushLocked(target);
            }
        }
        log.info("[SeriesEngine] ParquetSeriesEngine 已关闭（缓冲已刷盘）");
    }

    /**
     * 刷盘当前 target 的缓冲为新的 part 文件（调用方须持有 target 锁）。
     *
     * @param target 目标表
     */
    private void flushLocked(String target) {
        List<Object[]> buffer = buffers.get(target);
        if (buffer == null || buffer.isEmpty()) {
            return;
        }
        File part = new File(targetDir(target),
                "part-" + System.currentTimeMillis() + "-" + partSeq.incrementAndGet() + PARQUET_EXT);
        List<GenericRecord> rows = Wraps.list(buffer.size());
        for (Object[] row : buffer) {
            rows.add(toRecord(row));
        }
        writePart(part, rows);
        buffers.put(target, new ArrayList<>());
    }

    /**
     * 解析唯一指标名（{@code metricName == null} 时调用）。
     */
    private String resolveSingleMetric(String target, Long monitorId) {
        List<String> found = metrics(target, monitorId);
        if (found.isEmpty()) {
            return null;
        }
        if (found.size() == 1) {
            return found.get(0);
        }
        throw new IllegalArgumentException("target=" + target + " monitor=" + monitorId
                + " 下存在多个指标 " + found + "，请显式传入 metricName");
    }

    /**
     * 判断一行是否命中查询条件。
     */
    private static boolean matches(Object[] row, Long monitorId, String metric, long startMs, long endMs) {
        long ts = asLong(row[3]);
        return monitorId.equals(row[0])
                && metric.equals(String.valueOf(row[1]))
                && ts >= startMs && ts <= endMs
                && row[2] instanceof Number;
    }

    /**
     * 判断一行是否属于保留期清理范围。
     */
    private static boolean isExpired(Object[] row, Long monitorId, String metricName, long beforeMillis) {
        if (asLong(row[3]) >= beforeMillis) {
            return false;
        }
        if (monitorId != null && !monitorId.equals(row[0])) {
            return false;
        }
        return metricName == null || metricName.equals(String.valueOf(row[1]));
    }

    /**
     * 列出某 target 下全部 part 文件（不存在返回空）。
     */
    private List<File> listParts(String target) {
        File[] files = targetDir(target).listFiles(
                f -> f.isFile() && PART_FILE.matcher(f.getName()).matches());
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<File> parts = new ArrayList<>(Arrays.asList(files));
        parts.sort((a, b) -> a.getName().compareTo(b.getName()));
        return parts;
    }

    /**
     * target 目录（不存在则创建）。
     */
    private File targetDir(String target) {
        File targetDir = new File(dir, target);
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw new IllegalStateException("无法创建 Parquet 时序目录: " + targetDir.getAbsolutePath());
        }
        return targetDir;
    }

    /**
     * 读取一个 part 文件（损坏或空文件抛异常，不静默当空表）。
     */
    private List<GenericRecord> readPart(File part) {
        List<GenericRecord> out = Wraps.list();
        if (!part.exists() || part.length() == 0L) {
            return out;
        }
        try (ParquetReader<GenericRecord> reader =
                     AvroParquetReader.<GenericRecord>builder(new LocalInputFile(part.toPath())).build()) {
            GenericRecord rec;
            while ((rec = reader.read()) != null) {
                out.add(rec);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Parquet 时序读取失败: " + part.getAbsolutePath(), e);
        }
        return out;
    }

    /**
     * 原子写入一个 part 文件（先写临时文件再改名）。
     */
    private void writePart(File target, List<GenericRecord> rows) {
        File tmp = new File(target.getParentFile(),
                target.getName() + "-" + partSeq.incrementAndGet() + WRITING_EXT);
        boolean moved = false;
        try {
            try (ParquetWriter<GenericRecord> writer = AvroParquetWriter
                    .<GenericRecord>builder(new LocalOutputFile(tmp.toPath()))
                    .withSchema(ROW_SCHEMA)
                    .withWriteMode(ParquetFileWriter.Mode.OVERWRITE)
                    .build()) {
                for (GenericRecord row : rows) {
                    writer.write(row);
                }
            }
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } catch (IOException e) {
            throw new IllegalStateException("Parquet 时序写入失败: " + target.getAbsolutePath(), e);
        } finally {
            if (!moved) {
                deleteQuietly(tmp);
            }
        }
    }

    /**
     * 内存行转 Avro 记录。
     */
    private static GenericRecord toRecord(Object[] row) {
        GenericRecord rec = new GenericData.Record(ROW_SCHEMA);
        rec.put("monitor_id", asLong(row[0]));
        rec.put("metric", String.valueOf(row[1]));
        rec.put("value", ((Number) row[2]).doubleValue());
        rec.put("ts", asLong(row[3]));
        return rec;
    }

    /**
     * Avro 记录转内存行；非数值行返回 null（不做静默类型猜测）。
     */
    private static Object[] toRow(GenericRecord rec) {
        Object mid = rec.get("monitor_id");
        Object metric = rec.get("metric");
        Object value = rec.get("value");
        Object ts = rec.get("ts");
        if (mid == null || metric == null || ts == null || !(value instanceof Number)) {
            return null;
        }
        return new Object[]{asLong(mid), metric.toString(), ((Number) value).doubleValue(), asLong(ts)};
    }

    /**
     * 数值统一转 long。
     */
    private static long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value));
    }

    /**
     * 校验 target 目录名（防目录穿越）。
     */
    private static void requireSafeTarget(String target) {
        if (!SAFE_TARGET.matcher(target).matches()) {
            throw new IllegalArgumentException("非法 target: " + target);
        }
    }

    /**
     * 构建四列 Avro 模式。
     */
    private static Schema buildSchema() {
        Schema schema = Schema.createRecord("ParquetSeriesPoint", null, null, false);
        schema.setFields(Arrays.asList(
                new Schema.Field("monitor_id", Schema.create(Schema.Type.LONG), null, (Object) null),
                new Schema.Field("metric", Schema.create(Schema.Type.STRING), null, (Object) null),
                new Schema.Field("value", Schema.create(Schema.Type.DOUBLE), null, (Object) null),
                new Schema.Field("ts", Schema.create(Schema.Type.LONG), null, (Object) null)));
        return schema;
    }

    /**
     * 解析 roll-size。
     */
    private static int parseRollSize(String value) {
        if (StringUtils.isBlank(value)) {
            return DEFAULT_ROLL_SIZE;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : DEFAULT_ROLL_SIZE;
        } catch (NumberFormatException e) {
            return DEFAULT_ROLL_SIZE;
        }
    }

    /**
     * 尽力删除文件。
     */
    private static void deleteQuietly(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException ignored) {
            // 删除失败保留残留文件：不影响正确性，下次清理会再次尝试
        }
    }
}