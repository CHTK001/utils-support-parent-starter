package com.chua.travel.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.model.TimeRawMatcher;
import com.chua.travel.model.TimeRawPage;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.model.TimeRawStat;
import com.chua.travel.spi.TimeRawEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JDBC 版时间回溯引擎（SPI {@code jdbc}）：事件行走 {@code Engine} 分片表，
 * 序号走计数表，逐列差异与行像整体以 JSON 存列。
 *
 * <p>物理表 {@code travel_event_yyyyMMdd}（分片键 {@code ingest_time}，粒度默认按天），
 * 计数表 {@code travel_seq}。分片建表由本实现按固定全字段 DDL 完成（{@code CREATE TABLE
 * IF NOT EXISTS}），跨分片读写复用 {@code Engine} 的 {@code shardedInsert/shardedQuery}，
 * 与 {@code JdbcEngine} 注册分片数据源同一套规则。</p>
 *
 * <p><b>能力边界</b>：{@code read/count} 按落库时间窗收窄分片后在内存侧过滤其余条件，
 * 适合「按表/按行/按时间」的回溯浏览；跨百万级全表扫描应先按时间窗收窄。
 * {@code purge} 的 {@code limit} 按分片粒度近似（逐分片 DELETE，不跨库方言写 LIMIT）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "jdbc", order = 10)
public class JdbcTimeRawEngine implements TimeRawEngine {

    /**
     * 日志。
     */
    private static final Logger log = LoggerFactory.getLogger(JdbcTimeRawEngine.class);

    /**
     * 逻辑表名。
     */
    static final String LOGIC_TABLE = "travel_event";

    /**
     * 序号计数表名。
     */
    static final String SEQ_TABLE = "travel_seq";

    /**
     * 分片时间列。
     */
    static final String INGEST_COL = "ingest_time";

    /**
     * 列清单（建表与查询共用）。
     */
    static final String COLUMNS = "seq BIGINT NOT NULL, kind VARCHAR(32), source_id VARCHAR(64),"
            + " db_name VARCHAR(128), tbl_name VARCHAR(128), op VARCHAR(16), pk_hash VARCHAR(64),"
            + " before_json TEXT, after_json TEXT, changed_json TEXT, payload_json TEXT,"
            + " event_time TIMESTAMP, ingest_time TIMESTAMP, save_time TIMESTAMP,"
            + " expire_at BIGINT, actor VARCHAR(128), trace_id VARCHAR(64), cdc_position VARCHAR(128),"
            + " tags_json TEXT";

    /**
     * 分片时间格式（Asia/Shanghai，与 ShardRule 默认一致）。
     */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private volatile Engine engine;
    private volatile ShardKey shardKey = ShardKey.DAY;
    private volatile long numberShardSize = 100_000L;
    private final Set<String> ensured = new LinkedHashSet<>();
    private final AtomicLong seqFallback = new AtomicLong(0L);

    /**
     * 无参构造（供 SPI 创建；无数据源时调用会明确失败，不静默写内存假数据）。
     */
    public JdbcTimeRawEngine() {
    }

    /**
     * 宿主注入数据源：引擎按数据库产品名走 {@code Engine.create(product)} 门户。
     *
     * @param dataSource 宿主数据源
     * @return 当前引擎
     */
    public JdbcTimeRawEngine withDataSource(DataSource dataSource) {
        if (dataSource == null) {
            return this;
        }
        Engine created = engineFor(dataSource);
        if (created == null) {
            throw new IllegalStateException("未注册与当前数据源匹配的 JDBC 引擎 SPI 实现（需装配对应厂商引擎模块）");
        }
        created.addDataSource("default", new EngineDataSource<DataSource>() {
            private Dialect dialect = dialectOf(dataSource);

            @Override
            public String name() {
                return "default";
            }

            @Override
            public DataSource getSource() {
                return dataSource;
            }

            @Override
            public EngineDataSource<DataSource> setSource(Object source) {
                throw new UnsupportedOperationException("时间回溯数据源运行期不支持替换，请重新装配");
            }

            @Override
            public Dialect getDialect() {
                return dialect;
            }

            @Override
            public EngineDataSource<DataSource> setDialect(Dialect value) {
                if (value != null) {
                    this.dialect = value;
                }
                return this;
            }

            @Override
            public String url() {
                return null;
            }

            @Override
            public String username() {
                return null;
            }

            @Override
            public String password() {
                return null;
            }
        });
        this.engine = created;
        ensureFixedTables();
        this.engine.registerShardRule(new ShardRule(LOGIC_TABLE, shardKey, INGEST_COL, numberShardSize, "Asia/Shanghai"));
        return this;
    }

    /**
     * 配置分片粒度（默认按天）。
     *
     * @param key             分片键
     * @param numberShardSize 数值分片每片上限（仅 NUMBER 用）
     * @return 当前引擎
     */
    public JdbcTimeRawEngine withShardKey(ShardKey key, long numberShardSize) {
        this.shardKey = key == null ? ShardKey.DAY : key;
        this.numberShardSize = numberShardSize > 0 ? numberShardSize : 100_000L;
        Engine running = engine;
        if (running != null) {
            running.registerShardRule(new ShardRule(LOGIC_TABLE, this.shardKey, INGEST_COL,
                    this.numberShardSize, "Asia/Shanghai"));
        }
        return this;
    }

    @Override
    public String engine() {
        return "jdbc";
    }

    @Override
    public boolean available() {
        return engine != null;
    }

    @Override
    public long append(TimeRawRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("记录不能为空");
        }
        long seq = nextSeq();
        insertAll(List.of(record.withSeq(seq)));
        return seq;
    }

    @Override
    public int appendAll(List<TimeRawRecord> batch) {
        if (batch == null || batch.isEmpty()) {
            return 0;
        }
        List<TimeRawRecord> stored = new ArrayList<>(batch.size());
        for (TimeRawRecord record : batch) {
            if (record == null) {
                continue;
            }
            stored.add(record.withSeq(nextSeq()));
        }
        insertAll(stored);
        return stored.size();
    }

    /**
     * 批量写入已分配序号的记录。
     *
     * @param batch 记录
     */
    private void insertAll(List<TimeRawRecord> batch) {
        if (batch.isEmpty()) {
            return;
        }
        Engine running = requireEngine();
        List<Map<String, Object>> rows = new ArrayList<>(batch.size());
        for (TimeRawRecord record : batch) {
            rows.add(toRow(record));
        }
        ensureShardTables(rows);
        running.shardedInsert(LOGIC_TABLE, rows);
    }

    @Override
    public TimeRawRecord get(long seq) {
        Engine running = requireEngine();
        for (String shard : ensured) {
            try {
                List<Map<String, Object>> rows = running.querySql(
                        "SELECT * FROM " + SqlName.check(shard, "物理表名") + " WHERE seq = ?", seq);
                if (rows != null && !rows.isEmpty()) {
                    return toRecord(rows.get(0));
                }
            } catch (Exception e) {
                log.debug("[travel] 按序号读取分片 {} 失败: {}", shard, e.getMessage());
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
        Engine running = engine;
        if (running == null) {
            return seqFallback.get();
        }
        try {
            Object value = running.queryValue("SELECT seq_value FROM " + SEQ_TABLE + " WHERE id = 1");
            if (value instanceof Number number) {
                return number.longValue();
            }
        } catch (Exception e) {
            log.debug("[travel] 读取最大序号失败: {}", e.getMessage());
        }
        return seqFallback.get();
    }

    @Override
    public long cleanable(CleanPolicy policy) {
        if (policy == null || policy.unlimited()) {
            return 0L;
        }
        String where = cleanWhere(policy);
        if (where.isEmpty()) {
            return 0L;
        }
        Object[] params = cleanParams(policy);
        long total = 0L;
        Engine running = requireEngine();
        for (String shard : ensured) {
            try {
                Object value = running.queryValue("SELECT COUNT(*) AS c FROM "
                        + SqlName.check(shard, "物理表名") + " WHERE " + where, params);
                if (value instanceof Number number) {
                    total += number.longValue();
                }
            } catch (Exception e) {
                log.debug("[travel] 分片 {} 可清理计数失败: {}", shard, e.getMessage());
            }
        }
        return total;
    }

    @Override
    public int purge(CleanPolicy policy, int limit) {
        if (policy == null || policy.unlimited()) {
            return 0;
        }
        String where = cleanWhere(policy);
        if (where.isEmpty()) {
            return 0;
        }
        Object[] params = cleanParams(policy);
        Engine running = requireEngine();
        int removed = 0;
        for (String shard : List.copyOf(ensured)) {
            if (limit > 0 && removed >= limit) {
                break;
            }
            try {
                removed += running.executeSql("DELETE FROM " + SqlName.check(shard, "物理表名")
                        + " WHERE " + where, params);
            } catch (Exception e) {
                log.warn("[travel] 分片 {} 清理失败: {}", shard, e.getMessage());
            }
        }
        return removed;
    }

    @Override
    public List<TimeRawStat> shardStats() {
        Engine running = requireEngine();
        List<TimeRawStat> stats = new ArrayList<>();
        for (String shard : ensured) {
            String safe = SqlName.check(shard, "物理表名");
            long count = 0L;
            long earliest = 0L;
            long latest = 0L;
            try {
                Object value = running.queryValue("SELECT COUNT(*) AS c FROM " + safe);
                if (value instanceof Number number) {
                    count = number.longValue();
                }
            } catch (Exception e) {
                log.debug("[travel] 分片 {} 计数失败: {}", shard, e.getMessage());
            }
            try {
                List<Map<String, Object>> rows = running.querySql(
                        "SELECT MIN(ingest_time) AS earliest, MAX(ingest_time) AS latest FROM " + safe);
                if (rows != null && !rows.isEmpty()) {
                    earliest = timeOf(getCi(rows.get(0), "earliest"));
                    latest = timeOf(getCi(rows.get(0), "latest"));
                }
            } catch (Exception e) {
                log.debug("[travel] 分片 {} 跨度失败: {}", shard, e.getMessage());
            }
            stats.add(new TimeRawStat(shard, count, earliest, latest));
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
        return Set.copyOf(ensured);
    }

    @Override
    public void close() {
        Engine running = engine;
        engine = null;
        if (running != null) {
            try {
                running.close();
            } catch (Exception e) {
                log.debug("[travel] 关闭引擎失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 确保计数表存在。
     */
    private void ensureFixedTables() {
        Engine running = requireEngine();
        running.executeSql("CREATE TABLE IF NOT EXISTS " + SEQ_TABLE
                + " (id BIGINT NOT NULL PRIMARY KEY, seq_value BIGINT NOT NULL)");
    }

    /**
     * 取引擎实例（未装配时明确失败）。
     *
     * @return 引擎
     */
    private Engine requireEngine() {
        Engine running = engine;
        if (running == null) {
            throw new IllegalStateException("TimeRawEngine 未装配数据源（宿主需注册 DataSource 或显式调用 withDataSource）");
        }
        return running;
    }

    /**
     * 取下一个全局序号：计数表 UPDATE + SELECT，失败回落进程内原子（只差不丢）。
     *
     * @return 序号
     */
    private long nextSeq() {
        Engine running = engine;
        if (running == null) {
            return seqFallback.incrementAndGet();
        }
        try {
            int updated = running.executeSql("UPDATE " + SEQ_TABLE + " SET seq_value = seq_value + 1 WHERE id = 1");
            if (updated == 0) {
                running.executeSql("INSERT INTO " + SEQ_TABLE + " (id, seq_value) VALUES (1, 1)");
                return 1L;
            }
            Object value = running.queryValue("SELECT seq_value FROM " + SEQ_TABLE + " WHERE id = 1");
            if (value instanceof Number number) {
                long current = number.longValue();
                seqFallback.accumulateAndGet(current, Math::max);
                return current;
            }
        } catch (Exception e) {
            log.warn("[travel] 计数表取号失败，回落进程内序号: {}", e.getMessage());
        }
        return seqFallback.incrementAndGet();
    }

    /**
     * 按本批样本行确保目标分片表存在（全字段 DDL）。
     *
     * @param rows 样本行
     */
    private void ensureShardTables(List<Map<String, Object>> rows) {
        Engine running = requireEngine();
        ShardRule rule = running.shardRuleOf(LOGIC_TABLE);
        if (rule == null) {
            rule = new ShardRule(LOGIC_TABLE, shardKey, INGEST_COL, numberShardSize, "Asia/Shanghai");
        }
        Set<String> tables = new LinkedHashSet<>();
        for (Map<String, Object> row : rows) {
            Object shardValue = row.get(INGEST_COL);
            if (shardValue == null) {
                continue;
            }
            if (shardKey == ShardKey.NUMBER) {
                shardValue = row.get("seq");
            }
            tables.add(rule.tableNameOf(shardValue));
        }
        for (String table : tables) {
            running.executeSql("CREATE TABLE IF NOT EXISTS " + SqlName.check(table, "物理表名")
                    + " (" + COLUMNS + ")");
            ensured.add(table);
        }
    }

    /**
     * 组装写入行。
     *
     * @param record 记录
     * @return 列 → 值
     */
    private Map<String, Object> toRow(TimeRawRecord record) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("seq", record.seq());
        row.put("kind", record.kind());
        row.put("source_id", record.sourceId());
        row.put("db_name", record.database());
        row.put("tbl_name", record.table());
        row.put("op", record.op());
        row.put("pk_hash", record.pkHash());
        row.put("before_json", Json.toJson(record.before()));
        row.put("after_json", Json.toJson(record.after()));
        row.put("changed_json", Json.toJson(record.changed()));
        row.put("payload_json", record.payload());
        row.put("event_time", new Timestamp(record.eventTime()));
        row.put("ingest_time", new Timestamp(record.ingestTime()));
        row.put("save_time", record.saveTime() > 0 ? new Timestamp(record.saveTime()) : null);
        row.put("expire_at", record.expireAt());
        row.put("actor", record.actor());
        row.put("trace_id", record.traceId());
        row.put("cdc_position", record.position());
        row.put("tags_json", Json.toJson(record.tags()));
        return row;
    }

    /**
     * 行转记录。
     *
     * @param row 查询结果行
     * @return 记录；空行返回 null
     */
    private TimeRawRecord toRecord(Map<String, Object> row) {
        if (row == null || row.isEmpty()) {
            return null;
        }
        Map<String, Object> before = jsonMap(textOf(getCi(row, "before_json")));
        Map<String, Object> after = jsonMap(textOf(getCi(row, "after_json")));
        Map<String, Object> changed = jsonMap(textOf(getCi(row, "changed_json")));
        Map<String, String> tags = jsonTags(textOf(getCi(row, "tags_json")));
        return new TimeRawRecord(
                longOf(getCi(row, "seq")),
                textOf(getCi(row, "kind")),
                textOf(getCi(row, "source_id")),
                textOf(getCi(row, "db_name")),
                textOf(getCi(row, "tbl_name")),
                textOf(getCi(row, "op")),
                textOf(getCi(row, "pk_hash")),
                before, after, changed,
                textOf(getCi(row, "payload_json")),
                timeOf(getCi(row, "event_time")),
                timeOf(getCi(row, "ingest_time")),
                timeOf(getCi(row, "save_time")),
                longOf(getCi(row, "expire_at")),
                textOf(getCi(row, "actor")),
                textOf(getCi(row, "trace_id")),
                textOf(getCi(row, "cdc_position")),
                tags);
    }

    /**
     * 按条件读取命中记录（按 seq 升序）。
     *
     * @param query 条件
     * @return 命中列表
     */
    private List<TimeRawRecord> matching(TimeRawQuery query) {
        Engine running = requireEngine();
        LocalDateTime from = toTime(query.ingest().from());
        LocalDateTime to = toTime(query.ingest().to());
        List<Map<String, Object>> rows = running.shardedQuery(LOGIC_TABLE, from, to, "seq", 0);
        long now = System.currentTimeMillis();
        List<TimeRawRecord> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            TimeRawRecord record = toRecord(row);
            if (record == null || record.expired(now)) {
                continue;
            }
            if (TimeRawMatcher.matches(record, query)) {
                out.add(record);
            }
        }
        return out;
    }

    /**
     * 按策略拼清理条件（三者 OR）。
     *
     * @param policy 策略
     * @return WHERE 条件；无有效条件返回空串
     */
    private String cleanWhere(CleanPolicy policy) {
        long now = System.currentTimeMillis();
        List<String> conditions = new ArrayList<>();
        conditions.add("(expire_at > 0 AND expire_at <= " + now + ")");
        if (policy.retentionDays() != null) {
            conditions.add("(ingest_time < ?)");
        }
        if (policy.maxCount() != null) {
            long threshold = maxSeq() - policy.maxCount();
            if (threshold > 0) {
                conditions.add("(seq <= " + threshold + ")");
            }
        }
        return String.join(" OR ", conditions);
    }

    /**
     * 清理条件参数（时间窗用绑定变量，避免把 Timestamp 拼进 SQL 造成语法错误）。
     *
     * @param policy 策略
     * @return 参数
     */
    private Object[] cleanParams(CleanPolicy policy) {
        if (policy != null && policy.retentionDays() != null) {
            long cutoff = System.currentTimeMillis() - policy.retentionDays() * 86_400_000L;
            return new Object[]{new Timestamp(cutoff)};
        }
        return new Object[0];
    }

    /**
     * 毫秒转本地时间（空返回 null）。
     *
     * @param millis 毫秒
     * @return 本地时间
     */
    private static LocalDateTime toTime(Long millis) {
        return millis == null ? null : LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), ZONE);
    }

    /**
     * 解析 JSON 对象为 Map（非法或空返回空 map）。
     *
     * @param json JSON 串
     * @return Map
     */
    private static Map<String, Object> jsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = Json.fromJson(json);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }

    /**
     * 解析 JSON 对象为字符串 Map（标签用）。
     *
     * @param json JSON 串
     * @return Map
     */
    private static Map<String, String> jsonTags(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : jsonMap(json).entrySet()) {
            out.put(entry.getKey(), entry.getValue() == null ? null : String.valueOf(entry.getValue()));
        }
        return out;
    }

    /**
     * 大小写不敏感取列（H2 返回大写、MySQL 返回小写）。
     *
     * @param row    结果行
     * @param column 列名
     * @return 值
     */
    private static Object getCi(Map<String, Object> row, String column) {
        Object value = row.get(column);
        if (value != null) {
            return value;
        }
        value = row.get(column.toUpperCase(java.util.Locale.ROOT));
        if (value != null) {
            return value;
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(column)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 取长整型。
     *
     * @param value 原值
     * @return 长整型；空/非法返回 0
     */
    private static long longOf(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    /**
     * 取文本。
     *
     * @param value 原值
     * @return 文本；空返回空串
     */
    private static String textOf(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 取毫秒时间。
     *
     * @param value 原值（Timestamp/Date/数字/字符串）
     * @return 毫秒；空返回 0
     */
    private static long timeOf(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.getTime();
        }
        if (value instanceof java.util.Date date) {
            return date.getTime();
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof LocalDateTime local) {
            return local.atZone(ZONE).toInstant().toEpochMilli();
        }
        return 0L;
    }

    /**
     * 按数据库产品名取具体 JDBC 引擎实例（MariaDB 回落 mysql 族）。
     *
     * @param dataSource 数据源
     * @return 引擎，全部未注册返回 null
     */
    private Engine engineFor(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product != null && !product.isBlank()) {
                String key = product.trim().toLowerCase(java.util.Locale.ROOT);
                Engine created = Engine.create(key);
                if (created != null) {
                    return created;
                }
                if (key.contains("mariadb") || key.contains("mysql")) {
                    created = Engine.create("mysql");
                    if (created != null) {
                        return created;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[travel] 引擎产品推断失败: {}", e.getMessage());
        }
        return Engine.create("h2");
    }

    /**
     * 按连接元数据推断方言（取不到返回 null）。
     *
     * @param dataSource 数据源
     * @return 方言
     */
    private Dialect dialectOf(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product != null) {
                Dialect dialect = Dialect.getExtension(product.toLowerCase(java.util.Locale.ROOT));
                if (dialect != null) {
                    return dialect;
                }
            }
        } catch (Exception e) {
            log.debug("[travel] 方言推断失败: {}", e.getMessage());
        }
        return null;
    }
}
