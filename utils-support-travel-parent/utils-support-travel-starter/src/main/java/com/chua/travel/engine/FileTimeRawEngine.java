package com.chua.travel.engine;

import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.model.TimeRawCodec;
import com.chua.travel.model.TimeRawMatcher;
import com.chua.travel.model.TimeRawPage;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.model.TimeRawStat;
import com.chua.travel.spi.TimeRawEngine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 文件版时间回溯引擎（SPI {@code file}）：每个分片一个 JSONL 文件，单机落盘、重启可载入。
 *
 * <p>目录结构：{@code <root>/travel_event_<yyyyMMdd>.jsonl}（默认按天分片，可配月/小时）。
 * 写入一律追加一行；查询在内存索引上过滤（首次访问时扫描目录载入）；清理按策略删除后
 * 重写受影响的分片文件（临时文件 + 原子替换）。</p>
 *
 * <p><b>能力边界</b>：单进程单写者，无跨进程锁；启动时全量扫描目录，适合中小体量
 * （十万级以内）或本地/嵌入场景；分片能力按目录文件声明。
 * 需要多实例并发写时用 JDBC/Redis 实现。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "file", order = 40)
public class FileTimeRawEngine implements TimeRawEngine {

    /**
     * 逻辑表名前缀（分片文件名基于它）。
     */
    static final String LOGIC_TABLE = "travel_event";

    /**
     * 文件后缀。
     */
    static final String SUFFIX = ".jsonl";

    private volatile Path root;

    private volatile ShardKey shardKey = ShardKey.DAY;

    private volatile ShardRule rule = new ShardRule(LOGIC_TABLE, ShardKey.DAY, "ingest_time", 100_000L, "Asia/Shanghai");

    private final ConcurrentSkipListMap<Long, TimeRawRecord> records = new ConcurrentSkipListMap<>();

    private final AtomicLong sequence = new AtomicLong(0L);

    private final Object loadLock = new Object();

    private volatile boolean loaded;

    @Override
    public String engine() {
        return "file";
    }

    @Override
    public boolean available() {
        return root != null;
    }

    /**
     * 配置存储目录（不存在则创建）。
     *
     * @param directory 目录路径
     * @return 当前引擎
     */
    public FileTimeRawEngine withDirectory(String directory) {
        if (directory == null || directory.isBlank()) {
            throw new IllegalArgumentException("文件回溯目录不能为空");
        }
        Path path = Paths.get(directory).toAbsolutePath();
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            throw new IllegalStateException("创建回溯目录失败: " + path + "（" + e.getMessage() + "）", e);
        }
        this.root = path;
        this.loaded = false;
        return this;
    }

    /**
     * 配置分片粒度。
     *
     * @param key 分片键
     * @return 当前引擎
     */
    public FileTimeRawEngine withShardKey(ShardKey key) {
        this.shardKey = key == null ? ShardKey.DAY : key;
        this.rule = new ShardRule(LOGIC_TABLE, this.shardKey, "ingest_time", 100_000L, "Asia/Shanghai");
        return this;
    }

    @Override
    public long append(TimeRawRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("记录不能为空");
        }
        ensureLoaded();
        long seq = sequence.incrementAndGet();
        TimeRawRecord stored = record.withSeq(seq);
        appendLine(shardOf(stored.ingestTime(), seq), stored);
        records.put(seq, stored);
        return seq;
    }

    @Override
    public int appendAll(List<TimeRawRecord> batch) {
        if (batch == null || batch.isEmpty()) {
            return 0;
        }
        int written = 0;
        for (TimeRawRecord record : batch) {
            if (record != null) {
                append(record);
                written++;
            }
        }
        return written;
    }

    @Override
    public TimeRawRecord get(long seq) {
        ensureLoaded();
        return records.get(seq);
    }

    @Override
    public TimeRawPage read(TimeRawQuery query) {
        ensureLoaded();
        TimeRawQuery q = query == null ? TimeRawQuery.all() : query;
        List<TimeRawRecord> matched = matching(q);
        int from = (int) Math.min(q.offset(), matched.size());
        int to = (int) Math.min((long) from + q.pageSize(), matched.size());
        return new TimeRawPage(matched.subList(from, to), matched.size(), q.pageNum(), q.pageSize());
    }

    @Override
    public long count(TimeRawQuery query) {
        ensureLoaded();
        return matching(query == null ? TimeRawQuery.all() : query).size();
    }

    @Override
    public long maxSeq() {
        ensureLoaded();
        return sequence.get();
    }

    @Override
    public long cleanable(CleanPolicy policy) {
        ensureLoaded();
        return collectCleanable(policy).size();
    }

    @Override
    public int purge(CleanPolicy policy, int limit) {
        ensureLoaded();
        List<TimeRawRecord> targets = collectCleanable(policy);
        int bound = limit <= 0 ? targets.size() : Math.min(limit, targets.size());
        Set<String> dirtyShards = new LinkedHashSet<>();
        int removed = 0;
        for (int i = 0; i < bound; i++) {
            TimeRawRecord record = targets.get(i);
            if (records.remove(record.seq()) != null) {
                dirtyShards.add(shardOf(record.ingestTime(), record.seq()));
                removed++;
            }
        }
        for (String shard : dirtyShards) {
            rewriteShard(shard);
        }
        return removed;
    }

    @Override
    public List<TimeRawStat> shardStats() {
        ensureLoaded();
        Map<String, List<TimeRawRecord>> grouped = new LinkedHashMap<>();
        for (TimeRawRecord record : records.values()) {
            grouped.computeIfAbsent(shardOf(record.ingestTime(), record.seq()), key -> new ArrayList<>())
                    .add(record);
        }
        List<TimeRawStat> stats = new ArrayList<>();
        for (Map.Entry<String, List<TimeRawRecord>> entry : grouped.entrySet()) {
            long earliest = Long.MAX_VALUE;
            long latest = Long.MIN_VALUE;
            for (TimeRawRecord record : entry.getValue()) {
                earliest = Math.min(earliest, record.ingestTime());
                latest = Math.max(latest, record.ingestTime());
            }
            stats.add(new TimeRawStat(entry.getKey(), entry.getValue().size(),
                    earliest == Long.MAX_VALUE ? 0L : earliest,
                    latest == Long.MIN_VALUE ? 0L : latest));
        }
        stats.sort(Comparator.comparing(TimeRawStat::shard));
        return List.copyOf(stats);
    }

    @Override
    public boolean supportsSharding() {
        return true;
    }

    @Override
    public ShardKey shardKey() {
        return shardKey;
    }

    @Override
    public Set<String> shardTables() {
        if (root == null || !Files.isDirectory(root)) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        try (var stream = Files.list(root)) {
            stream.filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                    .forEach(path -> names.add(path.getFileName().toString()
                            .substring(0, path.getFileName().toString().length() - SUFFIX.length())));
        } catch (IOException e) {
            return Set.of();
        }
        return names;
    }

    /**
     * 首次访问时扫描目录并建内存索引（失败抛可读异常，不静默当空库）。
     */
    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (loadLock) {
            if (loaded) {
                return;
            }
            if (root == null) {
                throw new IllegalStateException("FileTimeRawEngine 未配置目录（先调用 withDirectory）");
            }
            try (var stream = Files.list(root)) {
                List<Path> files = stream.filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                        .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                        .toList();
                for (Path file : files) {
                    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                        TimeRawRecord record = TimeRawCodec.fromJson(line);
                        if (record != null) {
                            records.put(record.seq(), record);
                            sequence.accumulateAndGet(record.seq(), Math::max);
                        }
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("载入回溯目录失败: " + root + "（" + e.getMessage() + "）", e);
            }
            loaded = true;
        }
    }

    /**
     * 按条件过滤（跳过过期记录）。
     *
     * @param query 条件
     * @return 命中列表（按 seq 升序）
     */
    private List<TimeRawRecord> matching(TimeRawQuery query) {
        long now = System.currentTimeMillis();
        List<TimeRawRecord> out = new ArrayList<>();
        for (TimeRawRecord record : records.values()) {
            if (record.expired(now)) {
                continue;
            }
            if (TimeRawMatcher.matches(record, query)) {
                out.add(record);
            }
        }
        return out;
    }

    /**
     * 追加一行到分片文件。
     *
     * @param shard  分片名
     * @param record 记录
     */
    private void appendLine(String shard, TimeRawRecord record) {
        try {
            Files.writeString(fileOf(shard), TimeRawCodec.toJson(record) + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("写入回溯分片失败: " + shard + "（" + e.getMessage() + "）", e);
        }
    }

    /**
     * 清理后重写分片文件（只保留内存索引里仍存在的记录）。
     *
     * @param shard 分片名
     */
    private void rewriteShard(String shard) {
        Path target = fileOf(shard);
        StringBuilder content = new StringBuilder();
        for (TimeRawRecord record : records.values()) {
            if (shard.equals(shardOf(record.ingestTime(), record.seq()))) {
                content.append(TimeRawCodec.toJson(record)).append(System.lineSeparator());
            }
        }
        try {
            if (content.length() == 0) {
                Files.deleteIfExists(target);
                return;
            }
            Path temp = root.resolve(shard + SUFFIX + ".tmp");
            Files.writeString(temp, content.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("重写回溯分片失败: " + shard + "（" + e.getMessage() + "）", e);
        }
    }

    /**
     * 分片文件路径。
     *
     * @param shard 分片名
     * @return 路径
     */
    private Path fileOf(String shard) {
        return root.resolve(shard + SUFFIX);
    }

    /**
     * 计算分片名（数值分片按 seq 段）。
     *
     * @param ingestTime 落库时间
     * @param seq        序号
     * @return 分片名
     */
    private String shardOf(long ingestTime, long seq) {
        Object value = shardKey == ShardKey.NUMBER ? seq : new java.sql.Timestamp(ingestTime);
        return rule.tableNameOf(value);
    }

    /**
     * 按策略收集可清理记录（过期优先，其次保留天数，最后最大条数）。
     *
     * @param policy 策略
     * @return 待清理记录（按 seq 升序）
     */
    private List<TimeRawRecord> collectCleanable(CleanPolicy policy) {
        if (policy == null || policy.unlimited()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        long cutoff = policy.retentionDays() == null ? Long.MIN_VALUE
                : now - policy.retentionDays() * 86_400_000L;
        long threshold = policy.maxCount() == null ? Long.MIN_VALUE : sequence.get() - policy.maxCount();
        List<TimeRawRecord> targets = new ArrayList<>();
        for (TimeRawRecord record : records.values()) {
            boolean expired = record.expired(now);
            boolean oldEnough = policy.retentionDays() != null && record.ingestTime() < cutoff;
            boolean overCount = threshold > 0 && record.seq() <= threshold;
            if (expired || oldEnough || overCount) {
                targets.add(record);
            }
        }
        return targets;
    }
}
