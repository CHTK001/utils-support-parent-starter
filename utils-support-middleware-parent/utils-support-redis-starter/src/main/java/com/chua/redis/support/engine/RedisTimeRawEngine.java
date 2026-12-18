package com.chua.redis.support.engine;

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
import com.chua.travel.spi.UrlConfigurableEngine;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Redis 版时间回溯引擎（SPI {@code redis}）：ZSET 存记录、自建分片键、行级过期。
 *
 * <p>存储结构：</p>
 * <ul>
 *   <li>分片 ZSET {@code travel_event_<yyyyMMdd>}：score = 全局 seq，member = 记录 JSON；
 *       按天/月/小时或数值区间分片（数值分片按 seq 段计算分片名）；</li>
 *   <li>分片登记集合 {@code travel:event:__shards}：SADD 每个分片名，查询/清理据此枚举；</li>
 *   <li>序号键 {@code travel:seq}：INCR 取号。</li>
 * </ul>
 *
 * <p><b>能力边界</b>：分片键与物理分片由本实现自己维护（{@code supportsSharding=true}）；
 * 查询在候选分片上按 seq 窗口取值后在内存侧过滤其余条件；行级过期在
 * {@link #purge} 与查询时（跳过并可选清理）处理，不依赖 Redis 的 key TTL——
 * 一条记录过期不应让整片消失。清理空分片时同步摘除登记项。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "redis", order = 20)
public class RedisTimeRawEngine implements TimeRawEngine, UrlConfigurableEngine {

    /**
     * 逻辑前缀（仅用于生成分片名与管理键）。
     */
    static final String LOGIC_PREFIX = "travel:event";

    /**
     * 分片登记集合。
     */
    static final String REGISTRY_KEY = LOGIC_PREFIX + ":__shards";

    /**
     * 全局序号键。
     */
    static final String SEQ_KEY = "travel:seq";

    private volatile JedisPool pool;

    private volatile boolean ownsPool;

    private volatile ShardKey shardKey = ShardKey.DAY;

    private volatile ShardRule rule = new ShardRule("travel_event", ShardKey.DAY, "ingest_time", 100_000L, "Asia/Shanghai");

    @Override
    public String engine() {
        return "redis";
    }

    @Override
    public boolean available() {
        return pool != null;
    }

    /**
     * 用连接串接线（{@code redis://host:port} 或 {@code host:port}）。
     *
     * @param url 连接串
     * @return 当前引擎
     */
    public RedisTimeRawEngine withUrl(String url) {
        close();
        String target = url == null ? "" : url.trim();
        if (target.startsWith("redis://") || target.startsWith("rediss://")) {
            this.pool = new JedisPool(target);
        } else {
            int colon = target.lastIndexOf(':');
            if (colon > 0) {
                this.pool = new JedisPool(target.substring(0, colon),
                        Integer.parseInt(target.substring(colon + 1)));
            } else {
                this.pool = new JedisPool(target.isEmpty() ? "127.0.0.1" : target, 6379);
            }
        }
        this.ownsPool = true;
        return this;
    }

    /**
     * 用宿主连接池接线（不接管其生命周期）。
     *
     * @param jedisPool 连接池
     * @return 当前引擎
     */
    public RedisTimeRawEngine withPool(JedisPool jedisPool) {
        close();
        this.pool = jedisPool;
        this.ownsPool = false;
        return this;
    }

    /**
     * 配置分片粒度。
     *
     * @param key 分片键
     * @return 当前引擎
     */
    public RedisTimeRawEngine withShardKey(ShardKey key) {
        this.shardKey = key == null ? ShardKey.DAY : key;
        this.rule = new ShardRule("travel_event", this.shardKey, "ingest_time", 100_000L, "Asia/Shanghai");
        return this;
    }

    @Override
    public long append(TimeRawRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("记录不能为空");
        }
        if (pool == null) {
            throw new IllegalStateException("RedisTimeRawEngine 未装配连接（先调用 withUrl/withPool）");
        }
        try (Jedis jedis = pool.getResource()) {
            long seq = jedis.incr(SEQ_KEY);
            String shard = shardOf(record.ingestTime(), seq);
            jedis.zadd(shard, seq, TimeRawCodec.toJson(record.withSeq(seq)));
            jedis.sadd(REGISTRY_KEY, shard);
            return seq;
        }
    }

    @Override
    public int appendAll(List<TimeRawRecord> records) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        int written = 0;
        for (TimeRawRecord record : records) {
            if (record == null) {
                continue;
            }
            append(record);
            written++;
        }
        return written;
    }

    @Override
    public TimeRawRecord get(long seq) {
        for (String shard : shards()) {
            for (String member : zrangeBySeq(shard, seq, seq + 1)) {
                TimeRawRecord record = TimeRawCodec.fromJson(member);
                if (record != null && record.seq() == seq) {
                    return record;
                }
            }
        }
        return null;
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
        if (pool == null) {
            return 0L;
        }
        try (Jedis jedis = pool.getResource()) {
            String value = jedis.get(SEQ_KEY);
            return value == null ? 0L : Long.parseLong(value);
        } catch (Exception e) {
            return 0L;
        }
    }

    @Override
    public long cleanable(CleanPolicy policy) {
        return collectCleanable(policy).size();
    }

    @Override
    public int purge(CleanPolicy policy, int limit) {
        List<TimeRawRecord> targets = collectCleanable(policy);
        int bound = limit <= 0 ? targets.size() : Math.min(limit, targets.size());
        Map<String, List<String>> byShard = new LinkedHashMap<>();
        for (int i = 0; i < bound; i++) {
            TimeRawRecord record = targets.get(i);
            byShard.computeIfAbsent(shardOf(record.ingestTime(), record.seq()), k -> new ArrayList<>())
                    .add(String.valueOf(record.seq()));
        }
        int removed = 0;
        try (Jedis jedis = pool.getResource()) {
            for (Map.Entry<String, List<String>> entry : byShard.entrySet()) {
                String shard = entry.getKey();
                List<String> members = bySeqMembers(jedis, shard, entry.getValue());
                if (members.isEmpty()) {
                    continue;
                }
                removed += (int) jedis.zrem(shard, members.toArray(new String[0]));
                if (jedis.zcard(shard) == 0) {
                    jedis.srem(REGISTRY_KEY, shard);
                }
            }
        }
        return removed;
    }

    @Override
    public List<TimeRawStat> shardStats() {
        List<TimeRawStat> stats = new ArrayList<>();
        if (pool == null) {
            return stats;
        }
        try (Jedis jedis = pool.getResource()) {
            for (String shard : shards()) {
                long count = jedis.zcard(shard);
                long earliest = 0L;
                long latest = 0L;
                for (String member : jedis.zrange(shard, 0, -1)) {
                    TimeRawRecord record = TimeRawCodec.fromJson(member);
                    if (record == null) {
                        continue;
                    }
                    earliest = earliest == 0L ? record.ingestTime() : Math.min(earliest, record.ingestTime());
                    latest = Math.max(latest, record.ingestTime());
                }
                stats.add(new TimeRawStat(shard, count, earliest, latest));
            }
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
        return Set.copyOf(shards());
    }

    @Override
    public void close() {
        JedisPool current = pool;
        pool = null;
        if (current != null && ownsPool) {
            current.close();
        }
        ownsPool = false;
    }

    /**
     * 全部已登记分片（按名字升序）。
     *
     * @return 分片名
     */
    private List<String> shards() {
        if (pool == null) {
            return List.of();
        }
        try (Jedis jedis = pool.getResource()) {
            List<String> names = new ArrayList<>(jedis.smembers(REGISTRY_KEY));
            names.sort(Comparator.naturalOrder());
            return names;
        }
    }

    /**
     * 按条件读取命中记录（按 seq 升序）。
     *
     * @param query 条件
     * @return 命中列表
     */
    private List<TimeRawRecord> matching(TimeRawQuery query) {
        long now = System.currentTimeMillis();
        List<TimeRawRecord> out = new ArrayList<>();
        for (String shard : shards()) {
            for (String member : zrangeBySeq(shard, query.seqFrom(), query.seqTo())) {
                TimeRawRecord record = TimeRawCodec.fromJson(member);
                if (record == null || record.expired(now)) {
                    continue;
                }
                if (TimeRawMatcher.matches(record, query)) {
                    out.add(record);
                }
            }
        }
        out.sort(Comparator.comparingLong(TimeRawRecord::seq));
        return out;
    }

    /**
     * 在分片上按 seq 窗口取值。
     *
     * @param shard 分片
     * @param from  起点（含，null 不限）
     * @param to    终点（不含，null 不限）
     * @return JSON 成员列表
     */
    private List<String> zrangeBySeq(String shard, Long from, Long to) {
        if (pool == null) {
            return List.of();
        }
        double min = from == null ? Double.NEGATIVE_INFINITY : from;
        double max = to == null ? Double.POSITIVE_INFINITY : (to > min ? to - 0.5 : min - 1);
        try (Jedis jedis = pool.getResource()) {
            return new ArrayList<>(jedis.zrangeByScore(shard, min, max));
        }
    }

    /**
     * 按 seq 值找回分片内成员（清理用）。
     *
     * @param jedis   连接
     * @param shard   分片
     * @param seqText 序号文本
     * @return 成员
     */
    private List<String> bySeqMembers(Jedis jedis, String shard, List<String> seqText) {
        if (seqText.isEmpty()) {
            return List.of();
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (String text : seqText) {
            long seq = Long.parseLong(text);
            min = Math.min(min, seq);
            max = Math.max(max, seq);
        }
        List<String> candidates = new ArrayList<>(jedis.zrangeByScore(shard, min, max));
        List<String> members = new ArrayList<>();
        for (String member : candidates) {
            TimeRawRecord record = TimeRawCodec.fromJson(member);
            if (record != null && seqText.contains(String.valueOf(record.seq()))) {
                members.add(member);
            }
        }
        return members;
    }

    /**
     * 按策略收集可清理记录（过期优先，其次保留天数，最后最大条数）。
     *
     * @param policy 策略
     * @return 待清理记录（按 seq 升序）
     */
    private List<TimeRawRecord> collectCleanable(CleanPolicy policy) {
        if (policy == null || policy.unlimited() || pool == null) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        long cutoff = policy.retentionDays() == null ? Long.MIN_VALUE
                : now - policy.retentionDays() * 86_400_000L;
        long threshold = policy.maxCount() == null ? Long.MIN_VALUE : maxSeq() - policy.maxCount();
        List<TimeRawRecord> all = new ArrayList<>();
        for (String shard : shards()) {
            for (String member : zrangeBySeq(shard, null, null)) {
                TimeRawRecord record = TimeRawCodec.fromJson(member);
                if (record != null) {
                    all.add(record);
                }
            }
        }
        all.sort(Comparator.comparingLong(TimeRawRecord::seq));
        List<TimeRawRecord> targets = new ArrayList<>();
        for (TimeRawRecord record : all) {
            boolean expired = record.expired(now);
            boolean oldEnough = policy.retentionDays() != null && record.ingestTime() < cutoff;
            boolean overCount = threshold > 0 && record.seq() <= threshold;
            if (expired || oldEnough || overCount) {
                targets.add(record);
            }
        }
        return targets;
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
}
