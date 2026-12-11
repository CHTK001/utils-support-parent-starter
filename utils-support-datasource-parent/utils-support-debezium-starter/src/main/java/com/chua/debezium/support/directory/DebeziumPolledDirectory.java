package com.chua.debezium.support.directory;

import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.config.debezium.DebeziumConnectorConfig;
import com.chua.datasource.support.config.debezium.DebeziumEnvironmentSetup;
import com.chua.debezium.support.collector.DebeziumOffsetStore;
import com.chua.debezium.support.environment.DebeziumConnectorDefaults;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import io.debezium.engine.format.Json;
import lombok.extern.slf4j.Slf4j;

import com.google.common.util.concurrent.ThreadFactoryBuilder;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Debezium CDC 目录轮询实现，基于 Debezium Engine。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class DebeziumPolledDirectory implements PolledDirectory {

    /**
     * JSON 解析器（位点解析）
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 逻辑监听路径（数据库名或表名）
     */
    private final String listenPath;

    /**
     * 目录轮询环境
     */
    private final DirectoryPollerEnvironment environment;

    /**
     * 已注册的监听器列表
     */
    private final List<PolledListener> listeners = new CopyOnWriteArrayList<>();

    /**
     * Debezium Engine 实例
     */
    private DebeziumEngine<ChangeEvent<String, String>> engine;

    /**
     * Debezium 执行线程池
     */
    private ExecutorService executor;

    /**
     * 续读起点（file:pos / LSN），可为空
     */
    private volatile String startPosition;

    /**
     * 运行标记
     */
    private volatile boolean running;

    /**
     * 位点存储
     */
    private DebeziumOffsetStore offsetStore;

    /**
     * 位点登记键
     */
    private String offsetStoreKey;

    /**
     * 已交付事件数（drain 判定）
     */
    private final AtomicLong delivered = new AtomicLong();

    /**
     * 最近交付时刻（纳秒）
     */
    private volatile long lastDeliverNanos = System.nanoTime();

    /**
     * 构造 Debezium CDC 轮询器（从引擎默认位点开始）。
     *
     * @param listenPath  逻辑路径（数据库名或表名）
     * @param environment 环境配置
     */
    public DebeziumPolledDirectory(String listenPath, DirectoryPollerEnvironment environment) {
        this(listenPath, environment, null);
    }

    /**
     * 构造 Debezium CDC 轮询器。
     *
     * @param listenPath    逻辑路径（数据库名或表名）
     * @param environment   环境配置
     * @param startPosition 续读起点（MySQL {@code file:pos} / PostgreSQL LSN），可为空
     */
    public DebeziumPolledDirectory(String listenPath, DirectoryPollerEnvironment environment,
                                   String startPosition) {
        this.listenPath = listenPath;
        this.environment = environment;
        this.startPosition = startPosition;
    }

    /**
     * 添加监听器
    */
    @Override
    public void addListener(PolledListener listener) {
        listeners.add(listener);
    }

    @Override
    public void seedPosition(String position) {
        this.startPosition = position;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * 开始
    */
    @Override
    public void start(DirectoryPollerEnvironment environment, DirectoryPollerExecutor pollerExecutor) {
 // 事件-driven, 执行器 传 空 即可

        // 环境自动检测与设置
        String connectorType = environment.getProperty("debezium.connector.type");
        boolean autoSetup = Boolean.parseBoolean(environment.getProperty("debezium.auto.setup", "false"));
        if (autoSetup && connectorType != null) {
            DebeziumEnvironmentSetup setup = ServiceProvider.of(DebeziumEnvironmentSetup.class)
                    .getExtension(connectorType);
            if (setup != null) {
                try {
                    log.info("[debezium-cdc] 环境检测: type={}", connectorType);
                    if (!setup.isReady(environment)) {
                        log.warn("[debezium-cdc] 环境未就绪，尝试自动配置: type={}", connectorType);
                        setup.setup(environment);
                        if (!setup.isReady(environment)) {
                            log.warn("[debezium-cdc] 环境自动配置后仍未就绪，部分功能可能不可用: type={}", connectorType);
                        } else {
                            log.info("[debezium-cdc] 环境自动配置成功: type={}", connectorType);
                        }
                    } else {
                        log.info("[debezium-cdc] 环境已就绪: type={}", connectorType);
                    }
                } catch (Exception e) {
                    log.error("[debezium-cdc] 环境设置失败: type={}, msg={}", connectorType, e.getMessage(), e);
                }
            }
        }

        Properties props = new Properties();
        props.setProperty("name", "debezium-" + listenPath);
        props.setProperty("offset.storage", "org.apache.kafka.connect.storage.FileOffsetBackingStore");
        props.setProperty("offset.storage.file.filename",
                environment.getProperty("offset.storage.file.filename", "debezium-offset.dat"));
        props.setProperty("offset.flush.interval.ms", "1000");
        props.setProperty("database.server.name", listenPath);
        props.setProperty("topic.prefix", listenPath);

        // 通过 SPI 查找连接器配置，自动映射环境属性
        String connectorClass = environment.getProperty("connector.class");

        if (connectorClass == null && connectorType != null) {
            DebeziumConnectorConfig config = ServiceProvider.of(DebeziumConnectorConfig.class)
                    .getExtension(connectorType);
            if (config != null) {
                connectorClass = config.connectorClass();
                config.configure(props, environment);
                log.info("[debezium-cdc] 连接器 SPI 自动配置: type={}, class={}", connectorType, connectorClass);
            }
        }

        if (connectorClass == null) {
            String byType = connectorType == null || connectorType.isBlank()
                    ? DebeziumConnectorDefaults.connectorClassFor("mysql")
                    : DebeziumConnectorDefaults.connectorClassFor(connectorType);
            if (byType == null) {
                // 不要静默回落到 MySQL：那会让 PostgreSQL/Oracle 的调用方拿到一个永远失败的任务
                throw new IllegalStateException("无法解析 Debezium 连接器类型: " + connectorType
                        + "，请显式设置 connector.class");
            }
            connectorClass = byType;
        }

        props.setProperty("connector.class", connectorClass);

        // 位点：用可回传的 OffsetBackingStore，启动前按 startPosition 预置
        offsetStore = new DebeziumOffsetStore();
        offsetStoreKey = offsetStore.register();
        props.setProperty("offset.storage", DebeziumOffsetStore.class.getName());
        props.setProperty(DebeziumOffsetStore.KEY_PROPERTY, offsetStoreKey);
        seedOffset();

 // 透传额外的 Debezium 属性：除本地映射用的 db.* / debezium.* 外全部放行，
 // 避免 table.include.list、decimal.handling.mode 等配置被静默丢弃
        for (var entry : environment.getProperties().entrySet()) {
            String k = entry.getKey();
            if (k == null || entry.getValue() == null) {
                continue;
            }
            if (k.startsWith("db.") || k.startsWith("debezium.")) {
                continue;
            }
            props.setProperty(k, entry.getValue());
        }

        // db.* → 连接器键；旧 snapshot.mode 归一为 3.x 名字；MySQL 补显式 server id
        DebeziumConnectorDefaults.applyEnvironment(props, environment.getProperties(), connectorType, listenPath);

        engine = DebeziumEngine.create(Json.class)
                .using(props)
                .notifying(record -> {
                    String value = record.value();
                    if (value == null) {
                        return;
                    }
                    dispatch(value);
                })
                // 引擎自行终止（连接失败、鉴权失败、连接器异常）时必须让监听方感知，
                // 否则调用方只看到「running=true 却再也收不到事件」，属静默失效。
                .using((success, message, error) -> {
                    running = false;
                    if (!success || error != null) {
                        notifyEngineFailure(message, error);
                    }
                })
                .build();

        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
                new ThreadFactoryBuilder().setNameFormat("debezium-" + listenPath + "-%d").setDaemon(true).build());
        executor.execute(engine);
        running = true;

        log.info("[debezium-cdc] CDC 已启动: listenPath={}, connectorClass={}", listenPath, connectorClass);
    }

    /**
     * 引擎异常终止时通知监听方：调用方据 {@code onError} 感知「监听已失效」。
     *
     * @param message 引擎返回的描述
     * @param error   异常，可为 null
     */
    private void notifyEngineFailure(String message, Throwable error) {
        if (error != null) {
            log.error("[debezium-cdc] CDC 引擎终止: listenPath={}, message={}", listenPath, message, error);
        } else {
            log.warn("[debezium-cdc] CDC 引擎结束: listenPath={}, message={}", listenPath, message);
        }
        EventObserver observer = EventObserver.builder()
                .currentPath(listenPath)
                .triggerFile(listenPath)
                .eventType(WatcherEvent.OVERFLOW)
                .build();
        Throwable cause = error != null ? error : new IllegalStateException("CDC 引擎已结束: " + message);
        for (PolledListener listener : listeners) {
            try {
                listener.onError(WatcherEvent.OVERFLOW, observer, cause);
            } catch (Exception e) {
                log.warn("[debezium-cdc] onError 回调失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 分发
     *
     * @param value 值
     */
    private void dispatch(String value) {
        String op = extractOp(value);
        String table = extractTable(value);
        if (table == null) {
            table = listenPath;
        }

        EventObserver observer = EventObserver.builder()
                .currentPath(listenPath)
                .triggerFile(table)
                .source(value)
                .build();

        for (PolledListener l : listeners) {
            try {
                switch (op) {
                    case "c" -> l.onCreate(WatcherEvent.CREATE, observer);
                    case "u" -> l.onModify(WatcherEvent.MODIFY, observer);
                    case "d" -> l.onDelete(WatcherEvent.DELETE, observer);
                    default -> log.warn("[debezium-cdc] 未知 CDC 操作类型: {}", op);
                }
            } catch (Exception e) {
                log.error("[debezium-cdc] 监听器处理异常", e);
            }
        }
        delivered.incrementAndGet();
        lastDeliverNanos = System.nanoTime();
    }

    @Override
    public String currentPosition() {
        if (offsetStore == null) {
            return null;
        }
        for (ByteBuffer value : offsetStore.currentOffset().values()) {
            String text = text(value);
            if (text == null) {
                continue;
            }
            try {
                Map<?, ?> json = MAPPER.readValue(text, Map.class);
                Object file = json.get("file");
                Object pos = json.get("pos");
                if (file != null && pos != null) {
                    return file + ":" + pos;
                }
                Object lsn = json.get("lsn");
                if (lsn != null) {
                    return String.valueOf(lsn);
                }
            } catch (Exception ignored) {
                // 非 JSON 位点跳过
            }
        }
        return null;
    }

    @Override
    public boolean drain(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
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

    /**
     * 预置续读位点。
     */
    private void seedOffset() {
        if (offsetStore == null || startPosition == null || startPosition.isBlank()) {
            return;
        }
        try {
            String key = "{\"server\":\"" + listenPath + "\"}";
            String value;
            int idx = startPosition.lastIndexOf(':');
            if (idx > 0 && startPosition.substring(idx + 1).chars().allMatch(Character::isDigit)) {
                value = "{\"file\":\"" + startPosition.substring(0, idx)
                        + "\",\"pos\":" + startPosition.substring(idx + 1) + ",\"ts_sec\":0,\"row\":0}";
            } else {
                value = "{\"lsn\":\"" + startPosition + "\"}";
            }
            offsetStore.seed(Map.of(
                    ByteBuffer.wrap(key.getBytes(StandardCharsets.UTF_8)),
                    ByteBuffer.wrap(value.getBytes(StandardCharsets.UTF_8))));
            log.info("[debezium-cdc] 位点已预置: {}", startPosition);
        } catch (Exception e) {
            log.warn("[debezium-cdc] 位点预置失败: {}", e.getMessage());
        }
    }

    /**
     * ByteBuffer 转文本。
     *
     * @param value 值
     * @return 文本
     */
    private static String text(ByteBuffer value) {
        if (value == null) {
            return null;
        }
        byte[] bytes = new byte[value.remaining()];
        value.duplicate().get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * extracttable
     *
     * @param value 值
     * @return extractTable的结果
     */
    private String extractTable(String value) {
        int idx = value.indexOf("\"table\":\"");
        if (idx < 0) {
            return null;
        }
        int start = idx + 9;
        int end = value.indexOf("\"", start);
        return end > start ? value.substring(start, end) : null;
    }

    /**
     * extractop
     *
     * @param value 值
     * @return extractOp的结果
     */
    private String extractOp(String value) {
        int idx = value.indexOf("\"op\":\"");
        if (idx < 0) {
            return "";
        }
        return idx + 6 < value.length() ? value.substring(idx + 6, idx + 7) : "";
    }

    /**
     * Upgrade
    */
    @Override
    public void upgrade() {
        // 由事件驱动，无需轮询
    }

    /**
     * 是否delegatedoperating系统
    */
    @Override
    public boolean isDelegatedOperatingSystem() {
        return true;
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
        running = false;
        if (engine != null) {
            try {
                engine.close();
            } catch (IllegalStateException e) {
                // 引擎已自行终止（连接失败/连接器异常）时再 close 会抛此异常，属正常收尾
                log.debug("[debezium] 引擎已终止，跳过关闭: {}", e.getMessage());
            } catch (IOException e) {
                log.debug("[debezium] 关闭引擎失败，已忽略: {}", e.getMessage());
            }
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        if (offsetStore != null) {
            offsetStore.stop();
            offsetStore.unregister();
            offsetStore = null;
        }
        listeners.clear();
    }
}