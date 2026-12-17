package com.chua.travel.engine;

import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.model.TimeRawMatcher;
import com.chua.travel.model.TimeRawPage;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.model.TimeRawStat;
import com.chua.travel.spi.TimeRawEngine;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存版时间回溯引擎（SPI {@code memory}）：单进程、按分片分组，用于测试与本地运行。
 *
 * <p>数据不落盘、进程退出即丢，不作为生产存储；能力位与 JDBC 实现保持同一形状，
 * 便于宿主在无数据源时按名切换。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "memory", order = 50)
public class MemoryTimeRawEngine implements TimeRawEngine {

    /**
     * 逻辑表名（分片名基于它生成）。
     */
    static final String LOGIC_TABLE = "travel_event";

    /**
     * 全局序号。
     */
    private final AtomicLong sequence = new AtomicLong(0L);

    /**
     * 按序号存储（天然有序，便于区间读）。
     */
    private final ConcurrentSkipListMap<Long, TimeRawRecord> records = new ConcurrentSkipListMap<>();

    /**
     * 分片粒度。
     */
    private volatile ShardKey shardKey = ShardKey.DAY;

    /**
     * 分片规则。
     */
    private volatile ShardRule rule = new ShardRule(LOGIC_TABLE, ShardKey.DAY, "ingest_time", 100_000L, "Asia/Shanghai");

    @Override
    public String engine() {
        return "memory";
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public long append(TimeRawRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("记录不能为空");
        }
        long seq = sequence.incrementAndGet();
        records.put(seq, record.withSeq(seq));
        return seq;
    }

    @Override
    public int appendAll(List<TimeRawRecord> batch) {
        if (batch == null || batch.isEmpty()) {
            return 0;
        }
        for (TimeRawRecord record : batch) {
            append(record);
        }
        return batch.size();
    }

    @Override
    public TimeRawRecord get(long seq) {
        return records.get(seq);
    }

    @Override
    public TimeRawPage read(TimeRawQuery query) {
        TimeRawQuery q = query == null ? TimeRawQuery.all() : query;
        List<TimeRawRecord> matched = matching(q);
        int from = (int) Math.min(q.offset(), matched.size());
        int to = (int) Math.min((long) from + q.pageSize(), matched.size());
        return new TimeRawPage(matched.subList(from, to), matched.size(), q.pageNum(), q.pageSize());
    }

    @Override
    public long count(TimeRawQuery query) {
        return matching(query == null ? TimeRawQuery.all() : query).size();
    }

    @Override
    public long maxSeq() {
        Map.Entry<Long, TimeRawRecord> last = records.lastEntry();
        return last == null ? 0L : last.getKey();
    }

    @Override
    public long cleanable(CleanPolicy policy) {
        return collectCleanable(policy).size();
    }

    @Override
    public int purge(CleanPolicy policy, int limit) {
        List<Long> targets = collectCleanable(policy);
        int bound = limit <= 0 ? targets.size() : Math.min(limit, targets.size());
        int removed = 0;
        for (int i = 0; i < bound; i++) {
            if (records.remove(targets.get(i)) != null) {
                removed++;
            }
        }
        return removed;
    }

    @Override
    public List<TimeRawStat> shardStats() {
        Map<String, List<TimeRawRecord>> grouped = new java.util.LinkedHashMap<>();
        for (TimeRawRecord record : records.values()) {
            grouped.computeIfAbsent(shardOf(record.ingestTime()), k -> new ArrayList<>()).add(record);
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
        stats.sort(java.util.Comparator.comparing(TimeRawStat::shard));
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
        Set<String> shards = new LinkedHashSet<>();
        for (TimeRawRecord record : records.values()) {
            shards.add(shardOf(record.ingestTime()));
        }
        return shards;
    }

    /**
     * 配置分片粒度（测试用，链式）。
     *
     * @param key 分片键
     * @return 当前引擎
     */
    public MemoryTimeRawEngine withShardKey(ShardKey key) {
        this.shardKey = key == null ? ShardKey.DAY : key;
        this.rule = new ShardRule(LOGIC_TABLE, this.shardKey, "ingest_time", 100_000L, "Asia/Shanghai");
        return this;
    }

    /**
     * 计算某时刻所在分片名。
     *
     * @param timestamp 毫秒
     * @return 分片名
     */
    private String shardOf(long timestamp) {
        return rule.tableNameOf(new Timestamp(timestamp));
    }

    /**
     * 按条件过滤（跳过过期记录，与 count 同口径）。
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
     * 按策略收集可清理序号（过期优先，其次保留天数，最后最大条数）。
     *
     * @param policy 策略
     * @return 待清理序号（升序）
     */
    private List<Long> collectCleanable(CleanPolicy policy) {
        long now = System.currentTimeMillis();
        Set<Long> targets = new LinkedHashSet<>();
        if (policy == null || policy.unlimited()) {
            return new ArrayList<>();
        }
        for (TimeRawRecord record : records.values()) {
            if (record.expired(now)) {
                targets.add(record.seq());
            }
        }
        if (policy.retentionDays() != null) {
            long cutoff = now - policy.retentionDays() * 86_400_000L;
            for (TimeRawRecord record : records.values()) {
                if (record.ingestTime() < cutoff) {
                    targets.add(record.seq());
                }
            }
        }
        if (policy.maxCount() != null) {
            long total = records.size() - targets.size();
            if (total > policy.maxCount()) {
                long drop = total - policy.maxCount();
                for (Map.Entry<Long, TimeRawRecord> entry : records.entrySet()) {
                    if (drop-- <= 0) {
                        break;
                    }
                    targets.add(entry.getKey());
                }
            }
        }
        List<Long> ordered = new ArrayList<>(targets);
        java.util.Collections.sort(ordered);
        return ordered;
    }
}
