package com.chua.clickhouse.support.collector;

import com.chua.clickhouse.support.engine.ClickHouseEngine;
import com.chua.clickhouse.support.engine.ClickHouseEngineSupport;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.model.PipelineState;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ClickHouse 主动采集器（{@link ActiveCollector} SPI，别名 {@code clickhouse}）。
 *
 * <p>按「游标列」增量轮询 ClickHouse 表，把新出现的行包装成 {@link DataEnvelope}
 * 交给管线（{@link DataHandler}）。与 CDC / Webhook 的被动推送对称：数据源不推送，
 * 由采集器自己定时拉取。</p>
 *
 * <h2>游标语义</h2>
 * 每个 topic（表名）各自维护一个游标值，查询固定为：
 * <pre>
 * SELECT * FROM &lt;table&gt; WHERE &lt;cursor&gt; &gt; ? ORDER BY &lt;cursor&gt; ASC LIMIT &lt;batch&gt;
 * </pre>
 * 批次全部交付成功后才推进游标；交付抛异常则游标原地不动，下一轮重投（至少一次）。
 * <b>游标列必须是单调递增且尽量唯一</b>（如 {@code DateTime64(3)} 采集时间、自增 id）：
 * 若多条记录共享同一游标值且跨批次边界，可能漏读同值记录，这是「游标轮询」的固有取舍，
 * 不是实现缺陷。
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("url", "jdbc:clickhouse://127.0.0.1:8123/monitor");
 * props.setProperty("username", "default");
 * props.setProperty("password", "");
 * props.setProperty("database", "monitor");        // url 未含时的回落
 * props.setProperty("cursor-column", "ts");         // 可选，默认 ts
 * props.setProperty("poll-interval-ms", "2000");    // 可选，默认 2000
 * props.setProperty("batch-size", "500");           // 可选，默认 500
 * ActiveCollector collector =
 *         ServiceProvider.of(ActiveCollector.class).getNewExtension("clickhouse", props);
 * }</pre>
 *
 * <p>宿主也可以注入已有 {@link Engine}（复用连接池）：{@code new ClickHouseActiveCollector(engine)}。
 * 此时本类不拥有引擎生命周期。</p>
 *
 * <h2>注册</h2>
 * <pre>
 * META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector
 *   clickhouse=com.chua.clickhouse.support.collector.ClickHouseActiveCollector
 * </pre>
 *
 * <p>topic 采用「表名」或「库.表」；表名与游标列都经 {@link SqlName#isWord(String)} 白名单校验后
 * 拼进 SQL，不接受任意表达式。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("clickhouse")
public class ClickHouseActiveCollector implements ActiveCollector, AutoCloseable {

    /**
     * 协议名
     */
    private static final String PROTOCOL = "CLICKHOUSE";

    /**
     * ClickHouse 默认 HTTP 端口
     */
    private static final int DEFAULT_PORT = 8123;

    /**
     * 默认游标列
     */
    private static final String DEFAULT_CURSOR_COLUMN = "ts";

    /**
     * 默认轮询间隔（毫秒）
     */
    private static final long DEFAULT_POLL_INTERVAL_MS = 2_000L;

    /**
     * 默认单批行数
     */
    private static final int DEFAULT_BATCH_SIZE = 500;

    /**
     * 本类创建的引擎（SPI 配置路径）；注入路径为 null，停止时不关闭外部引擎
     */
    private final Engine ownedEngine;

    /**
     * SQL 执行器
     */
    private final SqlExecutor executor;

    /**
     * 游标列名
     */
    private final String cursorColumn;

    /**
     * 轮询间隔（毫秒）
     */
    private final long pollIntervalMs;

    /**
     * 单批行数
     */
    private final int batchSize;

    /**
     * topic → 管线标识
     */
    private final Map<String, String> mappings = new ConcurrentHashMap<>();

    /**
     * topic → 当前游标值（最近一条已交付记录的游标列值）
     */
    private final Map<String, Object> cursors = new ConcurrentHashMap<>();

    /**
     * 已交付记录数
     */
    private final AtomicLong collected = new AtomicLong();

    /**
     * 失败轮次数
     */
    private final AtomicLong failed = new AtomicLong();

    /**
     * 最近一次错误
     */
    private volatile String lastError;

    /**
     * 运行状态
     */
    private volatile boolean running;

    /**
     * 轮询线程
     */
    private volatile Thread poller;

    /**
     * 数据处理器
     */
    private volatile DataHandler handler;

    /**
     * 通过 SPI 配置构造采集器。
     *
     * @param properties 配置：url（必填）、username、password、database、
     *                   cursor-column、poll-interval-ms、batch-size
     */
    public ClickHouseActiveCollector(Properties properties) {
        this(properties == null ? null : properties.getProperty("url"),
                properties == null ? null : properties.getProperty("username"),
                properties == null ? null : properties.getProperty("password"),
                properties == null ? null : properties.getProperty("database"),
                properties == null ? null : properties.getProperty("cursor-column"),
                longOf(properties, "poll-interval-ms", DEFAULT_POLL_INTERVAL_MS),
                intOf(properties, "batch-size", DEFAULT_BATCH_SIZE));
    }

    /**
     * 通过完整参数构造采集器（SPI 配置路径）。
     *
     * @param url             ClickHouse JDBC URL 或 HTTP URL
     * @param username        用户名
     * @param password        密码
     * @param database        数据库名（url 未含时使用）
     * @param cursorColumn    游标列名（空则默认 ts）
     * @param pollIntervalMs  轮询间隔（小于 1 按默认值）
     * @param batchSize       单批行数（小于 1 按默认值）
     */
    public ClickHouseActiveCollector(String url, String username, String password, String database,
                                     String cursorColumn, long pollIntervalMs, int batchSize) {
        this.cursorColumn = StringUtils.isNotBlank(cursorColumn) ? cursorColumn.trim() : DEFAULT_CURSOR_COLUMN;
        this.pollIntervalMs = pollIntervalMs > 0 ? pollIntervalMs : DEFAULT_POLL_INTERVAL_MS;
        this.batchSize = batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
        if (!SqlName.isWord(this.cursorColumn)) {
            throw new IllegalArgumentException("非法游标列名: " + this.cursorColumn);
        }
        Engine engine = null;
        SqlExecutor sqlExecutor = null;
        if (StringUtils.isNotBlank(url)) {
            try {
                ClickHouseEngine clickHouseEngine = new ClickHouseEngine();
                String[] parsed = ClickHouseEngineSupport.parseJdbcUrl(url, database);
                clickHouseEngine.addDataSource("default", parsed[0], Integer.parseInt(parsed[1]),
                        parsed[2], username, password);
                sqlExecutor = clickHouseEngine.getExecutor();
                if (sqlExecutor != null) {
                    engine = clickHouseEngine;
                } else {
                    log.warn("[ClickHouseActiveCollector] SqlExecutor 为空 url={}", url);
                }
            } catch (RuntimeException e) {
                log.error("[ClickHouseActiveCollector] 初始化失败 url={}", url, e);
            }
        } else {
            log.warn("[ClickHouseActiveCollector] url 未配置，采集器不可用");
        }
        this.ownedEngine = engine;
        this.executor = sqlExecutor;
    }

    /**
     * 通过注入已有 {@link Engine} 构造采集器（复用外部连接池，使用默认轮询参数）。
     *
     * <p>本类不拥有该引擎的生命周期。</p>
     *
     * @param engine 已注册 ClickHouse 数据源的引擎
     */
    public ClickHouseActiveCollector(Engine engine) {
        this(engine, DEFAULT_CURSOR_COLUMN, DEFAULT_POLL_INTERVAL_MS, DEFAULT_BATCH_SIZE);
    }

    /**
     * 通过注入已有 {@link Engine} 构造采集器并显式给出轮询参数。
     *
     * @param engine         已注册数据源的引擎
     * @param cursorColumn   游标列名
     * @param pollIntervalMs 轮询间隔（毫秒）
     * @param batchSize      单批行数
     */
    public ClickHouseActiveCollector(Engine engine, String cursorColumn, long pollIntervalMs, int batchSize) {
        String column = StringUtils.isNotBlank(cursorColumn) ? cursorColumn.trim() : DEFAULT_CURSOR_COLUMN;
        if (!SqlName.isWord(column)) {
            throw new IllegalArgumentException("非法游标列名: " + column);
        }
        this.cursorColumn = column;
        this.pollIntervalMs = pollIntervalMs > 0 ? pollIntervalMs : DEFAULT_POLL_INTERVAL_MS;
        this.batchSize = batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
        this.ownedEngine = null;
        this.executor = engine != null ? engine.getExecutor() : null;
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return DEFAULT_PORT;
    }

    /**
     * 启动轮询线程。
     *
     * <p><b>本采集器不监听端口</b>：{@code port} 仅为满足契约而存在，取值不影响行为。</p>
     *
     * @param port 未使用
     */
    @Override
    public synchronized void start(int port) {
        if (running) {
            return;
        }
        if (executor == null) {
            // 未配置连接时不启动线程：启动失败必须可见，不能假装在跑
            throw new IllegalStateException("ClickHouseActiveCollector 不可用：未配置 url 或 SqlExecutor 为空");
        }
        running = true;
        Thread thread = new Thread(this::pollLoop, "clickhouse-active-collector");
        thread.setDaemon(true);
        this.poller = thread;
        thread.start();
        log.info("[ClickHouseActiveCollector] started, cursor={}, interval={}ms, batch={}",
                cursorColumn, pollIntervalMs, batchSize);
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        Thread thread = this.poller;
        this.poller = null;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(Math.min(5_000L, pollIntervalMs + 1_000L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (ownedEngine != null) {
            try {
                ownedEngine.close();
            } catch (RuntimeException e) {
                log.warn("[ClickHouseActiveCollector] 引擎关闭异常: {}", e.getMessage(), e);
            }
        }
        log.info("[ClickHouseActiveCollector] stopped, collected={}, failed={}",
                collected.get(), failed.get());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * 释放资源：等价于 {@link #stop()}，便于宿主用 try-with-resources 管理。
     */
    @Override
    public void close() {
        stop();
    }

    @Override
    public void registerMapping(String topic, String pipelineId) {
        if (StringUtils.isBlank(topic) || StringUtils.isBlank(pipelineId)) {
            return;
        }
        String table = normalizeTopic(topic);
        mappings.put(table, pipelineId);
        log.info("[ClickHouseActiveCollector] registered mapping: {} -> {}", table, pipelineId);
    }

    @Override
    public void unregisterMapping(String topic) {
        if (StringUtils.isBlank(topic)) {
            return;
        }
        String table = normalizeTopic(topic);
        mappings.remove(table);
        // 游标一并清理：重新登记时从头拉取，避免复用旧位点漏掉中间数据
        cursors.remove(table);
        log.info("[ClickHouseActiveCollector] unregistered mapping: {}", table);
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(mappings);
    }

    @Override
    public Set<String> subscribedTopics() {
        return Set.copyOf(mappings.keySet());
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", PROTOCOL);
        status.put("running", running);
        status.put("mappings", mappings.size());
        status.put("topics", subscribedTopics());
        status.put("cursorColumn", cursorColumn);
        status.put("pollIntervalMs", pollIntervalMs);
        status.put("batchSize", batchSize);
        status.put("collected", collected.get());
        status.put("failed", failed.get());
        status.put("lastError", lastError);
        status.put("available", executor != null);
        return status;
    }

    /**
     * 手动触发一轮采集（测试与宿主手动补采入口）。
     *
     * <p>与轮询线程共用同一套游标：交付成功才推进游标。异常按 topic 隔离，
     * 单个表失败不影响其它表。</p>
     *
     * @return 本轮交付的记录数
     */
    public int pollOnce() {
        if (executor == null) {
            return 0;
        }
        DataHandler currentHandler = this.handler;
        if (currentHandler == null) {
            log.warn("[ClickHouseActiveCollector] 未注入 DataHandler，跳过本轮采集");
            return 0;
        }
        int delivered = 0;
        for (Map.Entry<String, String> entry : Map.copyOf(mappings).entrySet()) {
            String table = entry.getKey();
            String pipelineId = entry.getValue();
            try {
                delivered += pollTable(table, pipelineId, currentHandler);
            } catch (RuntimeException e) {
                failed.incrementAndGet();
                lastError = table + ": " + e.getMessage();
                log.error("[ClickHouseActiveCollector] 采集失败 table={} pipeline={}", table, pipelineId, e);
            }
        }
        return delivered;
    }

    /**
     * 轮询单表并把新行交给管线。
     *
     * @param table      表名
     * @param pipelineId 管线标识
     * @param currentHandler 数据处理器
     * @return 交付记录数
     */
    private int pollTable(String table, String pipelineId, DataHandler currentHandler) {
        Object cursor = cursors.get(table);
        String sql = String.format(
                "SELECT * FROM %s %sORDER BY %s ASC LIMIT %d",
                table,
                cursor == null ? "" : "WHERE " + cursorColumn + " > ? ",
                cursorColumn,
                batchSize);
        List<Map<String, Object>> rows = cursor == null
                ? executor.query(sql)
                : executor.query(sql, cursor);
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        Object lastCursor = null;
        for (Map<String, Object> row : rows) {
            Object rowCursor = pick(row, cursorColumn);
            if (rowCursor == null) {
                // 缺游标列的行无法排序/去重，跳过并留痕，避免重复投递
                log.warn("[ClickHouseActiveCollector] 行缺少游标列 {}，跳过 table={}", cursorColumn, table);
                continue;
            }
            DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(row));
            envelope.setPipelineId(pipelineId);
            envelope.setTimestamp(System.currentTimeMillis());
            envelope.setTopics(Set.of(table));
            envelope.setState(PipelineState.RECEIVED);
            envelope.addTrace("clickhouse-active-collector:" + table);
            // handle 抛异常时中断本批：游标不推进，下一轮重投（至少一次语义）
            currentHandler.handle(pipelineId, envelope);
            delivered++;
            collected.incrementAndGet();
            lastCursor = rowCursor;
        }
        if (lastCursor != null) {
            cursors.put(table, lastCursor);
        }
        return delivered;
    }

    /**
     * 轮询主循环。
     */
    private void pollLoop() {
        while (running) {
            try {
                pollOnce();
            } catch (RuntimeException e) {
                // pollOnce 已按 topic 隔离异常，此处兜底防止线程无声退出
                failed.incrementAndGet();
                lastError = e.getMessage();
                log.warn("[ClickHouseActiveCollector] 轮询异常", e);
            }
            try {
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /**
     * 从结果行中按列名取值（忽略驱动返回键的大小写差异）。
     *
     * <p>ClickHouse 驱动按列定义的原文返回列名，而 H2 等库返回大写；这里做大小写不敏感
     * 回退，避免「有数据却全部被判为缺游标列」。</p>
     *
     * @param row    结果行
     * @param column 目标列名
     * @return 列值，取不到返回 {@code null}
     */
    private static Object pick(Map<String, Object> row, String column) {
        Object value = row.get(column);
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
     * 归一化 topic：去空白；校验「表名」或「库.表」形态。
     *
     * <p>topic 会拼进 SQL 文本，必须白名单校验，不接受任意表达式。</p>
     *
     * @param topic 原始 topic
     * @return 归一化后的表名
     */
    private static String normalizeTopic(String topic) {
        String trimmed = topic.trim();
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length > 2) {
            throw new IllegalArgumentException("非法 topic（只允许 表名 或 库.表）: " + topic);
        }
        for (String part : parts) {
            if (!SqlName.isWord(part)) {
                throw new IllegalArgumentException("非法 topic: " + topic);
            }
        }
        return trimmed;
    }

    /**
     * 读取 long 属性，非法值回落默认。
     */
    private static long longOf(Properties properties, String key, long defaultValue) {
        if (properties == null) {
            return defaultValue;
        }
        try {
            String value = properties.getProperty(key);
            return StringUtils.isBlank(value) ? defaultValue : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 读取 int 属性，非法值回落默认。
     */
    private static int intOf(Properties properties, String key, int defaultValue) {
        if (properties == null) {
            return defaultValue;
        }
        try {
            String value = properties.getProperty(key);
            return StringUtils.isBlank(value) ? defaultValue : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}