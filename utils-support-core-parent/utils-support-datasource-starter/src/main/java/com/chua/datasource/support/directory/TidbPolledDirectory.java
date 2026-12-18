package com.chua.datasource.support.directory;

import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledDirectorySupport;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.engine.TidbCdcEngine;
import lombok.extern.slf4j.Slf4j;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * TiDB 的 {@link PolledDirectory} 实现（SPI 别名 {@code tidb}）：把 {@link TidbCdcEngine} 的行变更事件
 * 转成「目录条目」语义事件，供 datapool 等以目录监听方式消费。
 *
 * <p>事件映射：INSERT → {@link PolledListener#onCreate}、UPDATE → {@code onModify}、
 * DELETE → {@code onDelete}；观察者的 {@code triggerFile} 是表名、{@code currentPath} 是监听路径，
 * {@code source} 是 Debezium 兼容的 JSON（{@code {"op":"c|u|d","before":{},"after":{},"source":{"db","table"}}}），
 * 消费方沿用既有 {@code DebeziumCdcSupport#toEvent} 即可，不必为 TiDB 写第二套解析。</p>
 *
 * <p>环境键（{@link DirectoryPollerEnvironment}）：{@code url} 或 {@code db.url} 优先；
 * 否则用 {@code db.host} / {@code db.port} / {@code db.name} 拼 {@code jdbc:tidb://}；
 * {@code username} / {@code password}（兼容 {@code db.user}）；{@code tables} 或 {@code db.tables}（逗号分隔，可带库前缀）；
 * 轮询参数用 {@code cdc.interval} / {@code cdc.pageSize} / {@code cdc.maxRows} / {@code cdc.snapshot}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class TidbPolledDirectory implements PolledDirectory {

    /** 监听路径（逻辑目录名，如 {@code cdc-<taskId>}）。 */
    private final String listenPath;

    /** 已注册监听器。 */
    private final PolledDirectorySupport support = new PolledDirectorySupport("TidbPolledDirectory");

    /** 已交付事件数（drain 判定）。 */
    private final AtomicLong delivered = new AtomicLong();

    /** 最近交付时刻（纳秒）。 */
    private volatile long lastDeliverNanos = System.nanoTime();

    /** 底层引擎。 */
    private volatile TidbCdcEngine engine;

    /** 预置位点。 */
    private volatile String startPosition;

    /**
     * 构造轮询目录。
     *
     * @param listenPath  监听路径（逻辑目录名）
     * @param environment 环境配置
     */
    public TidbPolledDirectory(String listenPath, DirectoryPollerEnvironment environment) {
        this.listenPath = StringUtils.isEmpty(listenPath) ? "tidb" : listenPath;
        applyEnvironment(environment);
    }

    /**
     * 构造轮询目录（带续读位点）。
     *
     * @param listenPath    监听路径
     * @param environment   环境配置
     * @param startPosition 位点（轮询式实现只作记录，不重放停机期间的变更）
     */
    public TidbPolledDirectory(String listenPath, DirectoryPollerEnvironment environment, String startPosition) {
        this.listenPath = StringUtils.isEmpty(listenPath) ? "tidb" : listenPath;
        this.startPosition = startPosition;
        applyEnvironment(environment);
    }

    /**
     * 读取环境参数到引擎（构造期先建引擎，start 时再订阅）。
     *
     * @param environment 环境配置
     */
    private void applyEnvironment(DirectoryPollerEnvironment environment) {
        TidbCdcEngine created = new TidbCdcEngine();
        created.setIntervalMillis(pollIntervalOf(environment));
        created.setPageSize(intProperty(environment, "cdc.pageSize", 0));
        created.setMaxRows(intProperty(environment, "cdc.maxRows", 0));
        String snapshot = environment == null ? null : environment.getProperty("cdc.snapshot");
        if (snapshot != null && !snapshot.isBlank()) {
            created.setSnapshot(!"no_data".equalsIgnoreCase(snapshot));
        }
        created.onFailure(this::notifyFailure);
        this.engine = created;
    }

    /**
     * 解析轮询间隔：{@code cdc.interval} 优先，其次环境自带的轮询间隔。
     *
     * @param environment 环境配置
     * @return 毫秒
     */
    private static long pollIntervalOf(DirectoryPollerEnvironment environment) {
        int explicit = intProperty(environment, "cdc.interval", 0);
        if (explicit > 0) {
            return explicit;
        }
        if (environment != null && environment.getPollingInterval() > 0) {
            long interval = environment.getTimeUnit() == null
                    ? environment.getPollingInterval()
                    : environment.getTimeUnit().toMillis(environment.getPollingInterval());
            return Math.max(200L, interval);
        }
        return 2000L;
    }

    /**
     * 读取整型环境参数。
     *
     * @param environment 环境配置
     * @param key         键
     * @param fallback    默认值
     * @return 解析结果，缺失或非法时返回默认值
     */
    private static int intProperty(DirectoryPollerEnvironment environment, String key, int fallback) {
        String value = environment == null ? null : environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            log.warn("[tidb-cdc] 忽略非法环境参数 {}={}", key, value);
            return fallback;
        }
    }

    @Override
    public void addListener(PolledListener listener) {
        support.addListener(listener);
    }

    @Override
    public void seedPosition(String position) {
        this.startPosition = position;
    }

    @Override
    public String currentPosition() {
        TidbCdcEngine current = engine;
        return current == null ? null : current.position();
    }

    @Override
    public boolean isRunning() {
        return support.isRunning();
    }

    @Override
    public boolean isDelegatedOperatingSystem() {
        // 事件由订阅线程推送，不需要定时 upgrade
        return true;
    }

    @Override
    public void upgrade() {
        // 事件驱动，无轮询对比动作
    }

    @Override
    public void start(DirectoryPollerEnvironment environment, DirectoryPollerExecutor pollerExecutor) {
        if (!support.markRunning()) {
            return;
        }
        TidbCdcEngine current = engine == null ? new TidbCdcEngine() : engine;
        String url = urlOf(environment);
        String username = firstNonBlank(environment, "username", "db.user", "db.username");
        String password = firstNonBlank(environment, "password", "db.password", "db.passwd");
        Set<String> tables = tablesOf(environment);
        try {
            current.subscribe(url, username, password, tables, startPosition, event ->
                    dispatch(event.op(), event.table(), toJson(event)));
        } catch (Exception e) {
            support.markStopped();
            throw new IllegalStateException("启动 TiDB 轮询式 CDC 失败: " + e.getMessage(), e);
        }
        engine = current;
        log.info("[tidb-cdc] 轮询目录已启动: listenPath={}, tables={}", listenPath,
                tables.isEmpty() ? "ALL" : tables);
    }

    /**
     * 拼连接串：显式 {@code url} 优先，其次按 host/port/name 拼 {@code jdbc:tidb://}。
     *
     * @param environment 环境配置
     * @return JDBC 连接串
     */
    private static String urlOf(DirectoryPollerEnvironment environment) {
        String explicit = firstNonBlank(environment, "url", "db.url", "jdbcUrl", "jdbc.url");
        if (!StringUtils.isEmpty(explicit)) {
            return explicit.startsWith("jdbc:") ? explicit : "jdbc:tidb://" + stripScheme(explicit);
        }
        String host = firstNonBlank(environment, "db.host", "host", "hostname");
        String port = firstNonBlank(environment, "db.port", "port");
        String database = firstNonBlank(environment, "db.name", "db.database", "database");
        if (StringUtils.isEmpty(host)) {
            throw new IllegalStateException("缺少 TiDB 连接信息：请给 url（或 db.url），或 db.host + db.port + db.name");
        }
        return "jdbc:tidb://" + host + ":" + (StringUtils.isEmpty(port) ? "4000" : port) + "/"
                + StringUtils.defaultString(database, "");
    }

    /**
     * 去掉 {@code host:port/db} 之外可能出现的协议前缀。
     *
     * @param value 地址
     * @return 纯地址
     */
    private static String stripScheme(String value) {
        int idx = value.indexOf("://");
        return idx < 0 ? value : value.substring(idx + 3);
    }

    /**
     * 解析订阅表清单（逗号分隔）。
     *
     * @param environment 环境配置
     * @return 表集合（空表示整库）
     */
    private static Set<String> tablesOf(DirectoryPollerEnvironment environment) {
        String raw = firstNonBlank(environment, "tables", "db.tables", "table");
        Set<String> tables = new LinkedHashSet<>();
        if (StringUtils.isEmpty(raw)) {
            return tables;
        }
        for (String part : raw.split(",")) {
            if (!part.isBlank()) {
                tables.add(part.trim());
            }
        }
        return tables;
    }

    /**
     * 取第一个非空环境参数。
     *
     * @param environment 环境配置
     * @param keys        候选键
     * @return 值，全空时返回 null
     */
    private static String firstNonBlank(DirectoryPollerEnvironment environment, String... keys) {
        if (environment == null) {
            return null;
        }
        for (String key : keys) {
            String value = environment.getProperty(key);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /**
     * 分发一条事件。
     *
     * @param op     操作（INSERT/UPDATE/DELETE）
     * @param table  表名
     * @param source 事件 JSON
     */
    private void dispatch(String op, String table, String source) {
        WatcherEvent event = switch (op == null ? "" : op) {
            case "INSERT" -> WatcherEvent.CREATE;
            case "UPDATE" -> WatcherEvent.MODIFY;
            case "DELETE" -> WatcherEvent.DELETE;
            default -> null;
        };
        if (event == null) {
            log.warn("[tidb-cdc] 未知操作类型: {}", op);
            return;
        }
        EventObserver observer = EventObserver.builder()
                .currentPath(listenPath)
                .triggerFile(StringUtils.isEmpty(table) ? listenPath : table)
                .source(source)
                .eventType(event)
                .build();
        support.fire(observer);
        delivered.incrementAndGet();
        lastDeliverNanos = System.nanoTime();
    }

    /**
     * 订阅线程内部失败时通知监听方（避免只留日志）。
     *
     * @param error 异常
     */
    private void notifyFailure(Throwable error) {
        EventObserver observer = EventObserver.builder()
                .currentPath(listenPath)
                .triggerFile(listenPath)
                .eventType(WatcherEvent.OVERFLOW)
                .build();
        for (PolledListener listener : support.listeners()) {
            try {
                listener.onError(WatcherEvent.OVERFLOW, observer, error);
            } catch (Exception e) {
                log.warn("[tidb-cdc] onError 回调失败: {}", e.getMessage());
            }
        }
    }

    @Override
    public boolean drain(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        long last = delivered.get();
        long idle = 0;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            long now = delivered.get();
            if (now == last) {
                idle += 50;
                if (idle >= 300) {
                    return true;
                }
            } else {
                idle = 0;
                last = now;
            }
        }
        return false;
    }

    @Override
    public void close() {
        support.markStopped();
        TidbCdcEngine current = engine;
        if (current != null) {
            current.stop();
        }
        support.clearListeners();
    }

    /**
     * 把事件序列化成 Debezium 兼容 JSON（消费方沿用既有 {@code toEvent} 解析）。
     *
     * <p>{@code before} / {@code after} 用调用方给的 Map 原样输出；值按 JSON 标量规则处理，
     * 字符串做转义，无法表示的复杂值转成字符串，不静默丢字段。</p>
     *
     * @param event 事件
     * @return JSON 文本
     */
    static String toJson(CdcEvent event) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"op\":\"").append(opCode(event.op())).append('"');
        sb.append(",\"before\":");
        appendMap(sb, event.before());
        sb.append(",\"after\":");
        appendMap(sb, event.after());
        sb.append(",\"source\":{\"db\":");
        appendString(sb, event.database());
        sb.append(",\"table\":");
        appendString(sb, event.table());
        sb.append("},\"ts_ms\":").append(event.timestamp()).append('}');
        return sb.toString();
    }

    /**
     * 操作归一成 Debezium 的 op 码。
     *
     * @param op 操作
     * @return c / u / d
     */
    private static String opCode(String op) {
        return switch (op == null ? "" : op) {
            case "INSERT" -> "c";
            case "UPDATE" -> "u";
            case "DELETE" -> "d";
            default -> "r";
        };
    }

    /**
     * 输出对象。
     *
     * @param sb   输出
     * @param data 行
     */
    private static void appendMap(StringBuilder sb, Map<String, Object> data) {
        sb.append('{');
        if (data != null && !data.isEmpty()) {
            boolean first = true;
            for (Map.Entry<String, Object> entry : new LinkedHashMap<>(data).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendString(sb, entry.getKey());
                sb.append(':');
                appendValue(sb, entry.getValue());
            }
        }
        sb.append('}');
    }

    /**
     * 输出值（标量直出，复杂值转字符串）。
     *
     * @param sb    输出
     * @param value 值
     */
    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof byte[] bytes) {
            appendString(sb, Base64.getEncoder().encodeToString(bytes));
        } else {
            appendString(sb, String.valueOf(value));
        }
    }

    /**
     * 输出带转义的字符串。
     *
     * @param sb    输出
     * @param value 值
     */
    private static void appendString(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
