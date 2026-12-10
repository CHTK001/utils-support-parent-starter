package com.chua.parquet.support.sink;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.parquet.avro.AvroParquetWriter;
import org.apache.parquet.hadoop.ParquetFileWriter;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.io.LocalOutputFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Parquet Sink — 把管线数据落成本地 Parquet 分片文件（datalake {@link DataSink} SPI，类型 {@code parquet}）。
 *
 * <h2>为什么按「桶 + 分片」落盘</h2>
 * Parquet 不可追加，每条数据重写整文件不可行。本 Sink 按 {@code bucket}（默认 {@code topics}
 * 首个，无 topics 时取 {@code default}；可配为按日期分桶）累积写入缓冲，达到 {@code roll-rows}
 * 后滚动成一个新的 {@code part-*.parquet}，等同于数据湖的「按分区写小文件」。
 *
 * <h2>落盘结构</h2>
 * <pre>
 * &lt;dir&gt;/
 *   &lt;bucket&gt;/
 *     2026-12-10/
 *       part-1765330000000-7.parquet
 * </pre>
 * 每行两列：{@code dt string}（分桶日期）与 {@code payload string}（envelope 业务 Map 的 JSON）。
 * 用 JSON 保真而不是按字段展开：管线各阶段的字段集合不固定，按字段推断 Avro 模式会因
 * 前后字段不一致而写失败。
 *
 * <h2>配置（管线 DSL 的 sink 配置或实例级 setter，前者优先）</h2>
 * <pre>
 * {"type": "parquet", "dir": "./data/datalake", "bucket": "topic|none",
 *  "roll-rows": 5000, "flush-interval-ms": 60000}
 * </pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("parquet")
public class ParquetSink implements DataSink {

    /**
     * 桶名白名单（防目录穿越）
     */
    private static final Pattern SAFE_BUCKET = Pattern.compile("[A-Za-z0-9_\\u4e00-\\u9fa5][A-Za-z0-9_.\\-]{0,63}");

    /**
     * 默认每片行数
     */
    private static final int DEFAULT_ROLL_ROWS = 5_000;

    /**
     * 实例级基础目录
     */
    private volatile File dir;

    /**
     * 实例级分桶策略：topic（默认，按 topics 首个分桶）/ none（全部落 default）
     */
    private volatile String bucketMode = "topic";

    /**
     * 实例级每片行数
     */
    private volatile int rollRows = DEFAULT_ROLL_ROWS;

    /**
     * 桶 -> 未落盘行
     */
    private final Map<String, List<String>> buffers = new ConcurrentHashMap<>();

    /**
     * 片序号
     */
    private final AtomicLong partSeq = new AtomicLong();

    /**
     * 启动标记：仅供状态展示，不参与写入门控（宿主可先 write 后 start）
     */
    private volatile boolean started;

    /**
     * 写入一条数据。
     *
     * @param envelope 数据信封（{@code parsed} 为业务 Map）
     * @param config   可覆盖 {@code dir} / {@code bucket} / {@code roll-rows}
     * @return true 表示已受理（进入缓冲或已落盘）
     */
    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        if (envelope == null || envelope.getParsed() == null) {
            log.warn("[datalake-sink] ParquetSink 跳过空数据");
            return false;
        }
        File base = resolveDir(config);
        if (base == null) {
            log.error("[datalake-sink] ParquetSink 未配置基础目录 dir，数据未写入: traceId={}",
                    envelope.getTraceId());
            return false;
        }
        String bucket = resolveBucket(envelope, config);
        int roll = resolveRollRows(config);
        String payload;
        try {
            payload = Json.toJson(envelope.getParsed());
        } catch (RuntimeException e) {
            log.error("[datalake-sink] ParquetSink 序列化失败: traceId={}", envelope.getTraceId(), e);
            return false;
        }
        String key = base.getAbsolutePath() + "|" + bucket;
        List<String> buffer = buffers.computeIfAbsent(key, k -> new ArrayList<>());
        synchronized (buffer) {
            buffer.add(payload);
            if (buffer.size() >= roll) {
                flush(base, bucket, buffer);
            }
        }
        return true;
    }

    /**
     * 实例级基础目录。
     *
     * @param dir 目录
     * @return 当前 Sink
     */
    public ParquetSink withDir(String dir) {
        this.dir = toDir(dir);
        return this;
    }

    /**
     * 实例级分桶策略。
     *
     * @param bucketMode {@code topic} 或 {@code none}
     * @return 当前 Sink
     */
    public ParquetSink withBucketMode(String bucketMode) {
        this.bucketMode = bucketMode;
        return this;
    }

    /**
     * 实例级每片行数。
     *
     * @param rollRows 行数（≤0 回落默认）
     * @return 当前 Sink
     */
    public ParquetSink withRollRows(int rollRows) {
        this.rollRows = rollRows > 0 ? rollRows : DEFAULT_ROLL_ROWS;
        return this;
    }

    @Override
    public String type() {
        return "parquet";
    }

    @Override
    public void start() {
        this.started = true;
        log.info("[datalake-sink] ParquetSink 启动, dir={}, bucket={}, rollRows={}",
                dir == null ? null : dir.getAbsolutePath(), bucketMode, rollRows);
    }

    /**
     * 停止并刷盘全部缓冲。
     */
    @Override
    public void stop() {
        flushAll();
        this.started = false;
        log.info("[datalake-sink] ParquetSink 停止（缓冲已刷盘）");
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        // 访问型（非存储型）Sink：不对外暴露可查询数据源，落盘结果由文件目录直接消费
        return null;
    }

    /**
     * 立即刷盘全部缓冲（供宿主在关机前主动调用）。
     *
     * @return 本次刷出的片数
     */
    public int flushAll() {
        int parts = 0;
        for (Map.Entry<String, List<String>> entry : Map.copyOf(buffers).entrySet()) {
            String[] key = entry.getKey().split("\\|", 2);
            if (key.length != 2) {
                continue;
            }
            List<String> buffer = entry.getValue();
            synchronized (buffer) {
                if (buffer.isEmpty()) {
                    continue;
                }
                try {
                    flush(new File(key[0]), key[1], buffer);
                    parts++;
                } catch (RuntimeException e) {
                    log.error("[datalake-sink] ParquetSink 刷盘失败 dir={} bucket={}", key[0], key[1], e);
                }
            }
        }
        return parts;
    }

    /**
     * 把缓冲写成新的 part 文件（调用方须持有 buffer 锁）。
     *
     * @param base   基础目录
     * @param bucket 桶名
     * @param buffer 缓冲行（JSON 载荷）
     */
    private void flush(File base, String bucket, List<String> buffer) {
        if (buffer.isEmpty()) {
            return;
        }
        String day = LocalDate.now().toString();
        File bucketDir = new File(new File(base, bucket), day);
        if (!bucketDir.exists() && !bucketDir.mkdirs()) {
            throw new IllegalStateException("无法创建 Parquet 目录: " + bucketDir.getAbsolutePath());
        }
        File target = new File(bucketDir,
                "part-" + System.currentTimeMillis() + "-" + partSeq.incrementAndGet() + ".parquet");
        File tmp = new File(bucketDir, target.getName() + ".writing.parquet");
        Schema schema = schema();
        boolean moved = false;
        try {
            try (ParquetWriter<GenericRecord> writer = AvroParquetWriter
                    .<GenericRecord>builder(new LocalOutputFile(tmp.toPath()))
                    .withSchema(schema)
                    .withWriteMode(ParquetFileWriter.Mode.OVERWRITE)
                    .build()) {
                for (String payload : buffer) {
                    GenericRecord rec = new GenericData.Record(schema);
                    rec.put("dt", day);
                    rec.put("payload", payload);
                    writer.write(rec);
                }
            }
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            buffer.clear();
            log.info("[datalake-sink] ParquetSink 落盘 {} 条 -> {}", target.getName(), bucket + "/" + day);
        } catch (IOException | RuntimeException e) {
            // 失败不清空缓冲：下次 flush 重试，避免静默丢批
            log.error("[datalake-sink] ParquetSink 写入失败: {}", target.getAbsolutePath(), e);
            throw new IllegalStateException("ParquetSink 写入失败: " + target.getAbsolutePath(), e);
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp.toPath());
                } catch (IOException ignored) {
                    // 残留临时文件不影响正确性
                }
            }
        }
    }

    /**
     * 取本次写入的基础目录：config 覆盖实例配置。
     */
    private File resolveDir(Map<String, Object> config) {
        Object fromConfig = config == null ? null : config.get("dir");
        if (fromConfig != null) {
            File parsed = toDir(String.valueOf(fromConfig));
            if (parsed != null) {
                return parsed;
            }
        }
        return dir;
    }

    /**
     * 解析分桶名：{@code none} 全落 default，否则取 topics 首个，缺失回落 default。
     */
    private String resolveBucket(DataEnvelope envelope, Map<String, Object> config) {
        Object fromConfig = config == null ? null : config.get("bucket");
        String mode = fromConfig != null ? String.valueOf(fromConfig) : bucketMode;
        if ("none".equalsIgnoreCase(mode)) {
            return "default";
        }
        String bucket = "default";
        if (envelope.getTopics() != null) {
            for (String topic : envelope.getTopics()) {
                if (topic != null && !topic.isBlank()) {
                    bucket = topic;
                    break;
                }
            }
        }
        // 白名单校验：topic 来自外部推送，直接拼进目录会有穿越风险
        String safe = bucket.replaceAll("[^A-Za-z0-9_.\\-]", "_");
        if (safe.isEmpty() || !SAFE_BUCKET.matcher(safe).matches()) {
            safe = "default";
        }
        return safe;
    }

    /**
     * 取本次写入的每片行数：config 覆盖实例配置。
     */
    private int resolveRollRows(Map<String, Object> config) {
        Object fromConfig = config == null ? null : config.get("roll-rows");
        if (fromConfig instanceof Number n && n.intValue() > 0) {
            return n.intValue();
        }
        if (fromConfig != null) {
            try {
                int parsed = Integer.parseInt(String.valueOf(fromConfig).trim());
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // 非法值回落实例配置
            }
        }
        return rollRows;
    }

    /**
     * 目录转换（空值返回 null，不静默落到 CWD）。
     */
    private static File toDir(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        File file = new File(path.trim());
        if (!file.exists() && !file.mkdirs()) {
            log.warn("[datalake-sink] ParquetSink 无法创建目录: {}", file.getAbsolutePath());
            return null;
        }
        return file.isDirectory() ? file : null;
    }

    /**
     * 两列 Avro 模式：dt / payload。
     */
    private static Schema schema() {
        return SchemaBuilder.record("ParquetSinkRow").fields()
                .requiredString("dt")
                .requiredString("payload")
                .endRecord();
    }

    /**
     * 是否已 flush 过（测试与状态展示用）。
     *
     * @return 缓冲桶数量
     */
    public int pendingBuckets() {
        return (int) buffers.values().stream().filter(b -> !b.isEmpty()).count();
    }

    /**
     * 供状态展示的当前目录。
     *
     * @return 基础目录，未配置时 null
     */
    public File currentDir() {
        return dir;
    }

    /**
     * 供状态展示的启动标记。
     *
     * @return true 表示已 start
     */
    public boolean isStarted() {
        return started;
    }
}