package com.chua.mongodb.support.directory;

import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledDirectorySupport;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.directory.CdcEventJson;
import com.chua.mongodb.support.cdc.MongoCdcEngine;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MongoDB 的 {@link PolledDirectory} 实现（SPI 别名 {@code mongodb}）：把 {@link MongoCdcEngine} 的
 * change stream 事件转成「目录条目」语义事件。
 *
 * <p>事件映射：INSERT → {@code onCreate}、UPDATE → {@code onModify}、DELETE → {@code onDelete}；
 * {@code triggerFile} 是集合名、{@code currentPath} 是监听路径，{@code source} 是 Debezium 兼容 JSON
 * （{@link CdcEventJson} 统一产出），消费方沿用既有 {@code DebeziumCdcSupport#toEvent} 即可。</p>
 *
 * <p>环境键：{@code mongodb.url} 或 {@code url}（必填，{@code mongodb://...}）、{@code mongodb.username} /
 * {@code mongodb.password}（连接串未带凭据时使用）、{@code mongodb.tables} 或 {@code tables}（逗号分隔，
 * 支持 {@code 库.集合}）、{@code mongodb.before}（{@code required}/{@code when_available}，需 MongoDB 6.0+
 * 与集合 pre/post images；不填则 {@code before} 只含主键）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class MongoPolledDirectory implements PolledDirectory {

    /** 监听路径（逻辑目录名，如 {@code cdc-<taskId>}）。 */
    private final String listenPath;

    /** 监听器与运行状态支撑件。 */
    private final PolledDirectorySupport support = new PolledDirectorySupport("MongoPolledDirectory");

    /** 已交付事件数（drain 判定）。 */
    private final AtomicLong delivered = new AtomicLong();

    /** 底层引擎。 */
    private volatile MongoCdcEngine engine;

    /** 预置位点（resume token）。 */
    private volatile String startPosition;

    /** pre-image 模式。 */
    private final String beforeMode;

    /**
     * 构造轮询目录。
     *
     * @param listenPath  监听路径
     * @param environment 环境配置
     */
    public MongoPolledDirectory(String listenPath, DirectoryPollerEnvironment environment) {
        this(listenPath, environment, null);
    }

    /**
     * 构造轮询目录（带续读位点）。
     *
     * @param listenPath    监听路径
     * @param environment   环境配置
     * @param startPosition resume token，可为空
     */
    public MongoPolledDirectory(String listenPath, DirectoryPollerEnvironment environment, String startPosition) {
        this.listenPath = StringUtils.isEmpty(listenPath) ? "mongodb" : listenPath;
        this.startPosition = startPosition;
        this.beforeMode = environment == null ? null : environment.getProperty("mongodb.before");
        MongoCdcEngine created = new MongoCdcEngine();
        if (!StringUtils.isEmpty(beforeMode)) {
            created.setBeforeImage(beforeMode);
        }
        created.onFailure(this::notifyFailure);
        this.engine = created;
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
        MongoCdcEngine current = engine;
        return current == null ? null : current.position();
    }

    @Override
    public boolean isRunning() {
        return support.isRunning();
    }

    @Override
    public boolean isDelegatedOperatingSystem() {
        // 事件由 change stream 线程推送，不需要定时 upgrade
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
        MongoCdcEngine current = engine == null ? new MongoCdcEngine() : engine;
        String url = firstNonBlank(environment, "mongodb.url", "url", "db.url");
        String username = firstNonBlank(environment, "mongodb.username", "username", "db.user");
        String password = firstNonBlank(environment, "mongodb.password", "password", "db.password");
        Set<String> collections = tablesOf(environment);
        try {
            current.subscribe(url, username, password, collections, startPosition, event ->
                    dispatch(event.op(), event.table(), CdcEventJson.toDebeziumJson(event)));
        } catch (Exception e) {
            support.markStopped();
            throw new IllegalStateException("启动 MongoDB change stream 失败: " + e.getMessage(), e);
        }
        engine = current;
        log.info("[mongodb-cdc] 轮询目录已启动: listenPath={}, collections={}", listenPath,
                collections.isEmpty() ? "ALL" : collections);
    }

    /**
     * 解析订阅集合清单（逗号分隔）。
     *
     * @param environment 环境配置
     * @return 集合集合（空表示整库）
     */
    private static Set<String> tablesOf(DirectoryPollerEnvironment environment) {
        String raw = firstNonBlank(environment, "mongodb.tables", "tables", "db.tables", "table");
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
     * @param op         操作（INSERT/UPDATE/DELETE）
     * @param collection 集合名
     * @param source     事件 JSON
     */
    private void dispatch(String op, String collection, String source) {
        WatcherEvent event = switch (op == null ? "" : op) {
            case "INSERT" -> WatcherEvent.CREATE;
            case "UPDATE" -> WatcherEvent.MODIFY;
            case "DELETE" -> WatcherEvent.DELETE;
            default -> null;
        };
        if (event == null) {
            log.warn("[mongodb-cdc] 未知操作类型: {}", op);
            return;
        }
        EventObserver observer = EventObserver.builder()
                .currentPath(listenPath)
                .triggerFile(StringUtils.isEmpty(collection) ? listenPath : collection)
                .source(source)
                .eventType(event)
                .build();
        support.fire(observer);
        delivered.incrementAndGet();
    }

    /**
     * change stream 线程失败时通知监听方。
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
                log.warn("[mongodb-cdc] onError 回调失败: {}", e.getMessage());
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
        MongoCdcEngine current = engine;
        if (current != null) {
            current.stop();
        }
        support.clearListeners();
    }
}
