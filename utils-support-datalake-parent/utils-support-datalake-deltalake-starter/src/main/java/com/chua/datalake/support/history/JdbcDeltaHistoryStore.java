package com.chua.datalake.support.history;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DeltaConfigVersion;
import com.chua.datalake.support.model.DeltaEvent;
import com.chua.datalake.support.model.DeltaPage;
import com.chua.datalake.support.model.DeltaShardStat;
import com.chua.datalake.support.model.DeltaTimeRange;
import com.chua.datalake.support.spi.history.DeltaHistoryStore;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JDBC 版数据历史存储：事件行走 Engine 分片表，序号与配置版本走固定表。
 *
 * <p>事件表结构固定（与分片表自动建表口径不同：本表列已定死，建表 DDL 写全字段）：
 * {@code seq / trace_id / pipeline_id / service_id / source / topics_json / event_time /
 * ingest_time / payload_json / raw_json}。分片键默认按 {@code ingest_time} 按天分表
 * （{@code dl_history_event_yyyyMMdd}），可配月/小时/数值主键（数值时按 {@code seq} 分片序）。
 * 业务行（payload）不展开成列，整体以 JSON 存列，读回原样还原——历史日志的职责是留痕回放，
 * 不是再建一套业务表结构。</p>
 *
 * <p>全局 seq 用计数表 {@code dl_history_seq} 的原子自增实现：取号与插入在同一实现内串行化，
 * 单进程可用；多实例部署时计数表行锁保证不重号（更新返回新值）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
@Spi(value = "jdbc", order = 10)
public class JdbcDeltaHistoryStore implements DeltaHistoryStore {

    /** 事件逻辑表名。 */
    static final String LOGIC_TABLE = "dl_history_event";

    /** 配置版本表名。 */
    static final String CONFIG_TABLE = "dl_history_config";

    /** 序号计数表名。 */
    static final String SEQ_TABLE = "dl_history_seq";

    /** 分片列时间列名。 */
    static final String INGEST_COL = "ingest_time";

    private volatile Engine engine;
    private volatile ShardKey shardKey = ShardKey.DAY;
    private volatile long numberShardSize = 100000L;
    private final Set<String> ensured = new LinkedHashSet<>();
    private final AtomicLong seqFallback = new AtomicLong(0);

    public JdbcDeltaHistoryStore() {
    }

    /**
     * 宿主注入数据源：引擎按数据库产品名走 {@code Engine.create(product)} 门户
     * （{@code JdbcEngine} 是抽象基类，具体实现按厂商注册，如 h2 / mysql），
     * 数据源以匿名 {@link EngineDataSource} 注册（方言按连接元数据推断，取不到回落 null）。
     *
     * <p>实现无参构造供 SPI 创建；有数据源的宿主在装配后调本方法完成接线，
     * 无数据源时门户不装配（{@code getExtension("jdbc")} 返回的实例未接线，
     * 调用会以明确错误失败，而不是静默写内存假数据）。</p>
     *
     * @param dataSource 宿主数据源
     * @return 当前存储
     */
    public JdbcDeltaHistoryStore withDataSource(DataSource dataSource) {
        if (dataSource == null) {
            return this;
        }
        Engine created = engineFor(dataSource);
        if (created == null) {
            throw new IllegalStateException("未注册与当前数据源匹配的 JDBC 引擎 SPI 实现"
                    + "（需装配对应厂商引擎模块，如 utils-support-h2-starter / utils-support-mysql-starter）");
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
                throw new UnsupportedOperationException("历史存储数据源运行期不支持替换，请重新装配");
            }

            @Override
            public Dialect getDialect() {
                return dialect;
            }

            @Override
            public EngineDataSource<DataSource> setDialect(Dialect d) {
                if (d != null) {
                    this.dialect = d;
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
        engine.registerShardRule(new ShardRule(LOGIC_TABLE, shardKey, INGEST_COL, numberShardSize, "Asia/Shanghai"));
        // 只登记规则不在此预建空分片表：事件表结构固定，由本存储按全字段建表，
        // 避免预建的最小空表（仅 seq+ingest_time）挡住后续带样本行的自动建表。
        return this;
    }

    /**
     * 配置分片粒度（默认按天）。数值分片时 {@code numberShardSize} 为每片 seq 上限。
     *
     * @param key             分片键（DAY/MONTH/HOUR/NUMBER）
     * @param numberShardSize 数值分片每片行数上限，仅 NUMBER 用
     * @return 当前存储
     */
    public JdbcDeltaHistoryStore withShardKey(ShardKey key, long numberShardSize) {
        this.shardKey = key == null ? ShardKey.DAY : key;
        this.numberShardSize = numberShardSize > 0 ? numberShardSize : 100000L;
        if (engine != null) {
            engine.registerShardRule(new ShardRule(LOGIC_TABLE, shardKey, INGEST_COL, this.numberShardSize, "Asia/Shanghai"));
        }
        return this;
    }

    /** 按数据库产品名取具体 JDBC 引擎实例，未注册返回 null。 */
    private Engine engineFor(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product != null && !product.isBlank()) {
                String key = product.trim().toLowerCase(java.util.Locale.ROOT);
                Engine created = Engine.create(key);
                if (created != null) {
                    return created;
                }
                // MariaDB 只有 mysql 引擎实现（方言另有 mariadb 专属实现）：
                // 产品名直查落空时按 mysql 族兜底，否则切库后历史存储整体起不来。
                if (key.contains("mariadb") || key.contains("mysql")) {
                    created = Engine.create("mysql");
                    if (created != null) {
                        return created;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[delta-history] 引擎产品推断失败: {}", e.getMessage());
        }
        Engine fallback = Engine.create("h2");
        return fallback;
    }

    /** 按连接元数据推断方言名，取不到回落 null（引擎侧按默认方言处理分页等方言差异）。 */
    private Dialect dialectOf(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product != null) {
                Dialect d = Dialect.getExtension(product.toLowerCase(java.util.Locale.ROOT));
                if (d != null) {
                    return d;
                }
            }
        } catch (Exception e) {
            log.debug("[delta-history] 方言推断失败: {}", e.getMessage());
        }
        return null;
    }

    private Engine engine() {
        Engine e = engine;
        if (e == null) {
            throw new IllegalStateException("DeltaHistoryStore 未装配数据源（宿主需注册 DataSource 或显式调用 withDataSource）");
        }
        return e;
    }

    @Override
    public long append(DeltaEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("事件不能为空");
        }
        int written = appendAll(List.of(event));
        return written == 0 ? 0L : event.getSeq();
    }

    @Override
    public int appendAll(List<DeltaEvent> events) {
        if (events == null || events.isEmpty()) {
            return 0;
        }
        Engine e = engine();
        List<Map<String, Object>> rows = new ArrayList<>(events.size());
        for (DeltaEvent event : events) {
            if (event.getIngestTime() == null) {
                event.setIngestTime(LocalDateTime.now());
            }
            if (event.getEventTime() == null) {
                event.setEventTime(event.getIngestTime());
            }
            long seq = nextSeq();
            event.setSeq(seq);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("seq", seq);
            row.put("trace_id", event.getTraceId());
            row.put("pipeline_id", event.getPipelineId());
            row.put("service_id", event.getServiceId());
            row.put("source", event.getSource());
            row.put("topics_json", event.getTopics() == null ? "[]" : Json.toJson(new ArrayList<>(event.getTopics())));
            row.put("event_time", Timestamp.valueOf(event.getEventTime()));
            row.put("ingest_time", Timestamp.valueOf(event.getIngestTime()));
            row.put("payload_json", event.getPayload() == null ? "{}" : Json.toJson(event.payloadCopy()));
            row.put("raw_json", event.getRaw() == null ? "{}" : Json.toJson(event.getRaw()));
            rows.add(row);
        }
        ensureEventShardTables(rows);
        int affected = e.shardedInsert(LOGIC_TABLE, rows);
        for (Map<String, Object> row : rows) {
            recordEnsured(String.valueOf(row.get("ingest_time")));
        }
        return affected;
    }

    private void recordEnsured(String ignored) {
        // 分片表清单以 ensureShardTables 的实际建表结果为准，写入后不额外回查
    }

    /**
     * 按本批样本行确保目标分片表存在（事件表结构固定，全字段建表）。
     *
     * <p>结构化事件表（seq/trace/pipeline…）列已定死，建表 DDL 写全字段；
     * 表已存在则跳过。分片名由 {@link ShardRule} 计算，与 Engine 写入路由同口径。</p>
     */
    private void ensureEventShardTables(List<Map<String, Object>> rows) {
        Engine e = engine();
        ShardRule rule = e.shardRuleOf(LOGIC_TABLE);
        if (rule == null) {
            rule = new ShardRule(LOGIC_TABLE, shardKey, INGEST_COL, numberShardSize, "Asia/Shanghai");
        }
        java.util.Set<String> tables = new java.util.LinkedHashSet<>();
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
            e.executeSql("CREATE TABLE IF NOT EXISTS " + SqlName.check(table, "物理表名") + " ("
                    + "seq BIGINT NOT NULL, trace_id VARCHAR(64), pipeline_id VARCHAR(128),"
                    + " service_id VARCHAR(128), source VARCHAR(128), topics_json TEXT,"
                    + " event_time TIMESTAMP, ingest_time TIMESTAMP,"
                    + " payload_json TEXT, raw_json TEXT)");
            ensured.add(table);
        }
    }

    /** 取下一个全局 seq：计数表 {@code UPDATE … ; SELECT} 两步，失败回落进程内原子（只差不丢）。 */
    private long nextSeq() {
        Engine e = engine;
        if (e == null) {
            return seqFallback.incrementAndGet();
        }
        try {
            int updated = e.executeSql("UPDATE " + SEQ_TABLE + " SET seq_value = seq_value + 1 WHERE id = 1");
            if (updated == 0) {
                e.executeSql("INSERT INTO " + SEQ_TABLE + " (id, seq_value) VALUES (1, 1)");
                return 1L;
            }
            Object v = e.queryValue("SELECT seq_value FROM " + SEQ_TABLE + " WHERE id = 1");
            if (v instanceof Number n) {
                long current = n.longValue();
                seqFallback.accumulateAndGet(current, Math::max);
                return current;
            }
        } catch (Exception ex) {
            log.warn("[delta-history] 计数表取号失败，回落进程内序号: {}", ex.getMessage());
        }
        return seqFallback.incrementAndGet();
    }

    @Override
    public List<DeltaEvent> asOfSeq(long asOfSeq) {
        return readRange(new DeltaTimeRange(null, null, null, asOfSeq + 1));
    }

    @Override
    public List<DeltaEvent> asOfTime(LocalDateTime asOf) {
        if (asOf == null) {
            return readRange(DeltaTimeRange.all());
        }
        return readRange(new DeltaTimeRange(null, asOf.plusNanos(1), null, null));
    }

    @Override
    public List<DeltaEvent> readRange(DeltaTimeRange range) {
        DeltaTimeRange r = range == null ? DeltaTimeRange.all() : range;
        Engine e = engine();
        List<Map<String, Object>> rows = e.shardedQuery(LOGIC_TABLE, r.from(), r.to(), "seq", 0);
        List<DeltaEvent> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            DeltaEvent event = toEvent(row);
            if (event == null) {
                continue;
            }
            if (r.seqFrom() != null && event.getSeq() < r.seqFrom()) {
                continue;
            }
            if (r.seqTo() != null && event.getSeq() >= r.seqTo()) {
                continue;
            }
            if (r.from() != null && event.getIngestTime() != null && event.getIngestTime().isBefore(r.from())) {
                continue;
            }
            if (r.to() != null && event.getIngestTime() != null && !event.getIngestTime().isBefore(r.to())) {
                continue;
            }
            out.add(event);
        }
        out.sort(java.util.Comparator.comparingLong(DeltaEvent::getSeq));
        return out;
    }

    @Override
    public DeltaPage readRangePage(DeltaTimeRange range, int pageNum, int pageSize) {
        int pn = pageNum <= 0 ? 1 : pageNum;
        List<DeltaEvent> all = readRange(range);
        long total = all.size();
        if (pageSize <= 0) {
            return new DeltaPage(List.copyOf(all), total, pn, all.size(), 1);
        }
        long from = (long) (pn - 1) * pageSize;
        if (from >= total) {
            int pages = total == 0 ? 0 : (int) ((total + pageSize - 1) / pageSize);
            return new DeltaPage(List.of(), total, pn, pageSize, pages);
        }
        int to = (int) Math.min(total, from + pageSize);
        int pages = total == 0 ? 0 : (int) ((total + pageSize - 1) / pageSize);
        return new DeltaPage(List.copyOf(all.subList((int) from, to)), total, pn, pageSize, pages);
    }

    @Override
    public List<DeltaShardStat> shardStats() {
        Engine e = engine();
        List<String> tables = new ArrayList<>(shardTables());
        tables.sort(String::compareTo);
        List<DeltaShardStat> out = new ArrayList<>(tables.size());
        for (String table : tables) {
            String safe = SqlName.check(table, "物理表名");
            Object count = null;
            Object earliest = null;
            Object latest = null;
            try {
                count = e.queryValue("SELECT COUNT(*) FROM " + safe);
            } catch (Exception ex) {
                log.debug("[delta-history] 分片计数失败 {}: {}", safe, ex.getMessage());
            }
            try {
                var row = e.querySql("SELECT MIN(ingest_time) AS earliest, MAX(ingest_time) AS latest FROM " + safe);
                if (row != null && !row.isEmpty()) {
                    earliest = getCi(row.get(0), "earliest");
                    latest = getCi(row.get(0), "latest");
                }
            } catch (Exception ex) {
                log.debug("[delta-history] 分片时刻跨度失败 {}: {}", safe, ex.getMessage());
            }
            out.add(new DeltaShardStat(safe, count instanceof Number n ? n.longValue() : 0L,
                    timeOf(earliest), timeOf(latest)));
        }
        out.sort(java.util.Comparator.comparing(DeltaShardStat::tableName));
        return List.copyOf(out);
    }

    @Override
    public long countRange(DeltaTimeRange range) {
        DeltaTimeRange r = range == null ? DeltaTimeRange.all() : range;
        Engine e = engine();
        if (r.seqFrom() == null && r.seqTo() == null && r.from() == null && r.to() == null) {
            return e.shardedCount(LOGIC_TABLE, null, null);
        }
        return readRange(r).size();
    }

    @Override
    public long maxSeq() {
        Engine e = engine;
        if (e == null) {
            return seqFallback.get();
        }
        try {
            Object v = e.queryValue("SELECT COALESCE(MAX(seq_value), 0) FROM " + SEQ_TABLE);
            if (v instanceof Number n) {
                return n.longValue();
            }
        } catch (Exception ex) {
            return seqFallback.get();
        }
        return 0L;
    }

    @Override
    public long saveConfigVersion(String bizKey, String content, String operator) {
        if (bizKey == null || bizKey.isBlank()) {
            throw new IllegalArgumentException("业务键不能为空");
        }
        Engine e = engine();
        e.executeSql("INSERT INTO " + CONFIG_TABLE + " (biz_key, version, content, operator, created_at) "
                + "SELECT ?, COALESCE(MAX(version), 0) + 1, ?, ?, ? FROM " + CONFIG_TABLE + " WHERE biz_key = ?",
                bizKey, content, operator, Timestamp.valueOf(LocalDateTime.now()), bizKey);
        DeltaConfigVersion latest = latestConfigVersion(bizKey);
        return latest == null ? 0L : latest.version();
    }

    @Override
    public List<DeltaConfigVersion> configVersions(String bizKey) {
        Engine e = engine();
        List<Map<String, Object>> rows = e.querySql(
                "SELECT biz_key, version, content, operator, created_at FROM " + CONFIG_TABLE
                        + " WHERE biz_key = ? ORDER BY version ASC", bizKey);
        List<DeltaConfigVersion> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            out.add(toConfig(row));
        }
        return out;
    }

    @Override
    public DeltaConfigVersion latestConfigVersion(String bizKey) {
        Engine e = engine();
        List<Map<String, Object>> rows = e.querySql(
                "SELECT biz_key, version, content, operator, created_at FROM " + CONFIG_TABLE
                        + " WHERE biz_key = ? ORDER BY version DESC LIMIT 1", bizKey);
        if (rows.isEmpty()) {
            return null;
        }
        return toConfig(rows.get(0));
    }

    @Override
    public ShardKey shardKey() {
        return shardKey;
    }

    @Override
    public Set<String> shardTables() {
        // 诊断口径必须反映数据库里的真实分片：重启后本进程登记必然为空，
        // 故并入元数据中已存在的物理表（只查不建，不污染结构）。
        Set<String> tables = new LinkedHashSet<>(ensured);
        try {
            tables.addAll(discoverShardTables());
        } catch (Exception e) {
            log.debug("[delta-history] 分片表清单枚举失败: {}", e.getMessage());
        }
        return tables;
    }

    /** 枚举数据源里已存在的事件分片表（按物理表名升序）。 */
    private Set<String> discoverShardTables() {
        Set<String> tables = new LinkedHashSet<>();
        Engine e = engine;
        if (e == null) {
            return tables;
        }
        try (Connection conn = e.getDataSource() == null ? null : connectionOf(e)) {
            if (conn == null) {
                return tables;
            }
            java.sql.DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getTables(conn.getCatalog(), conn.getSchema(), null, new String[]{"TABLE"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && name.toLowerCase(java.util.Locale.ROOT).startsWith(LOGIC_TABLE + "_")) {
                        tables.add(name);
                    }
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("枚举事件分片表失败", ex);
        }
        return tables;
    }

    /** 从引擎默认数据源取连接（只读枚举用；连接由调用方关闭）。 */
    private Connection connectionOf(Engine e) throws Exception {
        Object source = e.getDataSource() == null ? null : e.getDataSource().getSource();
        if (source instanceof javax.sql.DataSource ds) {
            return ds.getConnection();
        }
        return null;
    }

    /** 建固定表（计数表 + 配置表）；事件分片表由 Engine 按样本行自动建。 */
    private void ensureFixedTables() {
        Engine e = engine;
        e.executeSql("CREATE TABLE IF NOT EXISTS " + SEQ_TABLE + " (id BIGINT PRIMARY KEY, seq_value BIGINT NOT NULL)");
        e.executeSql("CREATE TABLE IF NOT EXISTS " + CONFIG_TABLE
                + " (biz_key VARCHAR(255) NOT NULL, version BIGINT NOT NULL, content TEXT,"
                + " operator VARCHAR(128), created_at TIMESTAMP)");
    }

    private DeltaEvent toEvent(Map<String, Object> row) {
        if (row == null || row.isEmpty()) {
            return null;
        }
        DeltaEvent event = new DeltaEvent();
        event.setSeq(longOf(getCi(row, "seq")));
        event.setTraceId(textOf(getCi(row, "trace_id")));
        event.setPipelineId(textOf(getCi(row, "pipeline_id")));
        event.setServiceId(textOf(getCi(row, "service_id")));
        event.setSource(textOf(getCi(row, "source")));
        event.setEventTime(timeOf(getCi(row, "event_time")));
        event.setIngestTime(timeOf(getCi(row, "ingest_time")));
        String topicsJson = textOf(getCi(row, "topics_json"));
        if (topicsJson != null && !topicsJson.isBlank()) {
            try {
                List<String> topics = Json.fromJsonToList(topicsJson, String.class);
                event.setTopics(topics == null ? Set.of() : new LinkedHashSet<>(topics));
            } catch (Exception ignored) {
                event.setTopics(Set.of());
            }
        }
        String payloadJson = textOf(getCi(row, "payload_json"));
        if (payloadJson != null && !payloadJson.isBlank()) {
            try {
                Map<String, Object> payload = Json.fromJson(payloadJson);
                event.setPayload(payload == null ? Map.of() : payload);
            } catch (Exception ignored) {
                event.setPayload(Map.of());
            }
        }
        String rawJson = textOf(getCi(row, "raw_json"));
        if (rawJson != null && !rawJson.isBlank()) {
            try {
                Map<String, Object> raw = Json.fromJson(rawJson);
                event.setRaw(raw == null ? Map.of() : raw);
            } catch (Exception ignored) {
                event.setRaw(Map.of());
            }
        }
        return event;
    }

    private DeltaConfigVersion toConfig(Map<String, Object> row) {
        return new DeltaConfigVersion(
                textOf(getCi(row, "biz_key")),
                longOf(getCi(row, "version")),
                textOf(getCi(row, "content")),
                textOf(getCi(row, "operator")),
                timeOf(getCi(row, "created_at")));
    }

    /** 大小写不敏感取列（H2 返回大写、MySQL 返回小写）。 */
    private static Object getCi(Map<String, Object> row, String column) {
        Object v = row.get(column);
        if (v != null) {
            return v;
        }
        String upper = column.toUpperCase(java.util.Locale.ROOT);
        v = row.get(upper);
        if (v != null) {
            return v;
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(column)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static long longOf(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v != null) {
            try {
                return Long.parseLong(String.valueOf(v).trim());
            } catch (Exception ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static String textOf(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static LocalDateTime timeOf(Object v) {
        if (v instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (v instanceof java.sql.Date date) {
            return date.toLocalDate().atStartOfDay();
        }
        if (v instanceof java.util.Date date) {
            return LocalDateTime.ofInstant(date.toInstant(), java.time.ZoneId.systemDefault());
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (v != null) {
            try {
                return ShardKey.toLocalDateTime(v);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }
}
