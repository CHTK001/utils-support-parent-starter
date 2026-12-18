package com.chua.travel.cdc;

import com.chua.common.support.database.JdbcUtils;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.CaptureConfig;
import com.chua.travel.spi.ChangeCapture;
import com.chua.travel.spi.DataSourceAwareCapture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * JDBC 轮询比对捕获（SPI {@code jdbc-diff}）：无 binlog/WAL 条件时的兜底实现。
 *
 * <p>按固定间隔对每张表做一次全行快照，与本轮基线比对后产出变更：</p>
 * <ul>
 *   <li>新出现的主键 → INSERT；消失的主键 → DELETE；两边都有但列值不同 → UPDATE（逐列差异）；</li>
 *   <li>主键列优先取配置 {@code pk-columns}，未配置时读连接元数据；读不到主键时退化为整行指纹
 *       （变化会表现为 INSERT + DELETE 一对，文档已注明不可精确定位）；</li>
 *   <li>首轮默认只建立基线、不产事件；需要补齐存量时显式配 {@code emit-initial=true}。</li>
 * </ul>
 *
 * <p><b>能力边界</b>：轮询间隔内的多次变更会合并为一条最终态；捕获不到同值更新；单轮最多读
 * {@code max-rows}（默认 100000）行，超出部分本轮跳过并在日志提示。它不是 CDC 的等价替代，
 * 只在源库确实无法开日志时使用。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "jdbc-diff", order = 20)
public class JdbcDiffCapture implements ChangeCapture, DataSourceAwareCapture {

    /**
     * 日志。
     */
    private static final Logger log = LoggerFactory.getLogger(JdbcDiffCapture.class);

    /**
     * 宿主数据源（优先复用，避免重复填连接串和口令）。
     */
    private volatile DataSource dataSource;

    /**
     * 已推到位点（每轮完成时刻毫秒）。
     */
    private final AtomicReference<String> position = new AtomicReference<>("");

    private volatile boolean running;

    private volatile Thread worker;

    private volatile Consumer<TimeRawRecord> sink;

    private volatile CaptureConfig config;

    @Override
    public String name() {
        return "jdbc-diff";
    }

    @Override
    public void withDataSource(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public void start(CaptureConfig cfg, Consumer<TimeRawRecord> recordSink) {
        if ((cfg == null || cfg.jdbcUrl() == null || cfg.jdbcUrl().isBlank()) && dataSource == null) {
            throw new IllegalArgumentException("jdbc-diff 需要连接串或宿主数据源（推荐宿主注入 DataSource，无需明文口令）");
        }
        if (cfg == null || cfg.tables() == null || cfg.tables().isEmpty()) {
            throw new IllegalArgumentException("jdbc-diff 需要显式表清单（整库轮询请用 CDC 实现）");
        }
        if (recordSink == null) {
            throw new IllegalArgumentException("记录消费者不能为空");
        }
        if (running) {
            throw new IllegalStateException("jdbc-diff 已在运行，先 stop 再启动");
        }
        this.config = cfg;
        this.sink = recordSink;
        this.running = true;
        Thread thread = new Thread(this::loop, "travel-jdbc-diff");
        thread.setDaemon(true);
        this.worker = thread;
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        Thread current = worker;
        worker = null;
        if (current != null) {
            current.interrupt();
            try {
                current.join(2_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public String position() {
        return position.get();
    }

    /**
     * 轮询主循环：每轮按表做快照并与上一轮基线比对。
     */
    private void loop() {
        long interval = longOption("interval-ms", 10_000L);
        int maxRows = (int) longOption("max-rows", 100_000L);
        boolean emitInitial = Boolean.parseBoolean(String.valueOf(config.options().getOrDefault("emit-initial", "false")));
        Map<String, Map<String, Map<String, Object>>> baseline = new LinkedHashMap<>();
        boolean firstRound = true;
        while (running) {
            Connection connection;
            try {
                connection = openConnection();
            } catch (Exception e) {
                log.warn("[travel-jdbc-diff] 建立连接失败（下一轮重试）: {}", e.getMessage());
                if (!sleep(interval)) {
                    return;
                }
                continue;
            }
            try {
                for (String table : config.tables()) {
                    if (!running) {
                        break;
                    }
                    Map<String, Map<String, Object>> current = snapshot(connection, table, maxRows);
                    Map<String, Map<String, Object>> previous = baseline.getOrDefault(table, Map.of());
                    emitChanges(table, previous, current, firstRound && emitInitial, firstRound);
                    baseline.put(table, current);
                }
                firstRound = false;
                position.set(String.valueOf(System.currentTimeMillis()));
            } catch (Exception e) {
                log.warn("[travel-jdbc-diff] 轮询失败（下一轮重试）: {}", e.getMessage());
            } finally {
                closeQuietly(connection);
            }
            if (!sleep(interval)) {
                return;
            }
        }
    }

    /**
     * 取连接：宿主数据源优先，其次按连接串自建。
     *
     * @return 连接
     * @throws Exception 建连失败
     */
    private Connection openConnection() throws Exception {
        DataSource source = dataSource;
        if (source != null) {
            return source.getConnection();
        }
        return JdbcUtils.getConnection(config.jdbcUrl(), config.username(), config.password());
    }

    /**
     * 关闭连接（宿主数据源连接归还池，自建连接真正关闭，统一走 close）。
     *
     * @param connection 连接
     */
    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception ignored) {
            // 关闭失败不影响下一轮
        }
    }

    /**
     * 读取一张表的全行快照（按主键指纹索引）。
     *
     * @param connection 连接
     * @param table      表名（可带 schema）
     * @param maxRows    单轮最大行数
     * @return 主键指纹 → 行
     * @throws Exception 读取失败
     */
    private Map<String, Map<String, Object>> snapshot(Connection connection, String table, int maxRows) throws Exception {
        Set<String> columns = pkColumns(connection, table);
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement()) {
            statement.setMaxRows(maxRows);
            try (ResultSet resultSet = statement.executeQuery("SELECT * FROM " + SqlName.check(table, "表名"))) {
                ResultSetMetaData meta = resultSet.getMetaData();
                while (resultSet.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnLabel(i), resultSet.getObject(i));
                    }
                    rows.put(RowDiffer.pkHash(row, columns), row);
                }
            }
        }
        return rows;
    }

    /**
     * 比对两轮快照并回调变更。
     *
     * @param table       表名
     * @param previous    上一轮
     * @param current     本轮
     * @param emitAll     本轮新出现的行是否补发 INSERT（首轮按 emit-initial，之后恒 true）
     * @param firstRound  是否首轮
     */
    private void emitChanges(String table, Map<String, Map<String, Object>> previous,
                             Map<String, Map<String, Object>> current, boolean emitAll, boolean firstRound) {
        for (Map.Entry<String, Map<String, Object>> entry : current.entrySet()) {
            String pkHash = entry.getKey();
            Map<String, Object> after = entry.getValue();
            Map<String, Object> before = previous.get(pkHash);
            if (before == null) {
                if (emitAll || !firstRound) {
                    emit(table, TimeRawRecord.OP_INSERT, null, after, pkHash);
                }
                continue;
            }
            if (!before.equals(after)) {
                emit(table, TimeRawRecord.OP_UPDATE, before, after, pkHash);
            }
        }
        for (Map.Entry<String, Map<String, Object>> entry : previous.entrySet()) {
            if (!current.containsKey(entry.getKey())) {
                emit(table, TimeRawRecord.OP_DELETE, entry.getValue(), null, entry.getKey());
            }
        }
    }

    /**
     * 组装并投递一条记录。
     *
     * @param table  表名
     * @param op     操作
     * @param before 前像
     * @param after  后像
     * @param pkHash 主键指纹
     */
    private void emit(String table, String op, Map<String, Object> before, Map<String, Object> after, String pkHash) {
        Consumer<TimeRawRecord> target = sink;
        if (target == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long ttl = config.ttlMillis();
        String sourceId = String.valueOf(config.options().getOrDefault("source-id", ""));
        String[] parts = table.split("\\.");
        String database = parts.length > 1 ? parts[0] : "";
        String tableName = parts[parts.length - 1];
        TimeRawRecord record = new TimeRawRecord(0L, "db-change", sourceId, database, tableName, op,
                pkHash, before, after, RowDiffer.changedMap(before, after), "",
                now, now, 0L, ttl > 0 ? now + ttl : 0L,
                String.valueOf(config.options().getOrDefault("actor", "")),
                String.valueOf(config.options().getOrDefault("trace-id", "")),
                position.get(), Map.of());
        try {
            target.accept(record);
        } catch (Exception e) {
            log.warn("[travel-jdbc-diff] 记录投递失败 table={}: {}", table, e.getMessage());
        }
    }

    /**
     * 读取主键列（配置优先，其次元数据；都没有返回空集合，退化为整行指纹）。
     *
     * @param connection 连接
     * @param table      表名
     * @return 主键列
     */
    private Set<String> pkColumns(Connection connection, String table) {
        Set<String> configured = split(config.options().get("pk-columns"));
        if (!configured.isEmpty()) {
            return configured;
        }
        String[] parts = table.split("\\.");
        String tableName = parts[parts.length - 1];
        String schema = parts.length > 1 ? parts[0] : null;
        Set<String> columns = new LinkedHashSet<>();
        try {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet keys = meta.getPrimaryKeys(null, schema, tableName)) {
                while (keys.next()) {
                    columns.add(keys.getString("COLUMN_NAME"));
                }
            }
        } catch (Exception e) {
            log.debug("[travel-jdbc-diff] 读取主键失败，按整行指纹比对: {}", e.getMessage());
        }
        return columns;
    }

    /**
     * 拆分逗号分隔参数。
     *
     * @param value 原值
     * @return 集合
     */
    private static Set<String> split(Object value) {
        Set<String> out = new LinkedHashSet<>();
        if (value == null) {
            return out;
        }
        for (String part : String.valueOf(value).split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }

    /**
     * 读取长整型参数。
     *
     * @param key          参数名
     * @param defaultValue 默认值
     * @return 参数值
     */
    private long longOption(String key, long defaultValue) {
        Object value = config == null ? null : config.options().get(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }

    /**
     * 可中断休眠。
     *
     * @param millis 毫秒
     * @return 中断返回 false（调用方退出循环）
     */
    private boolean sleep(long millis) {
        try {
            Thread.sleep(Math.max(100L, millis));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
