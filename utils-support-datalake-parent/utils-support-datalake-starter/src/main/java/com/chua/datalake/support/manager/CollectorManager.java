package com.chua.datalake.support.manager;

import com.chua.datalake.support.lookup.ServiceLookup;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.datalake.support.spi.collection.PassiveCollector;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 被动采集器管理器。
 *
 * <p>负责从 {@link ServiceLookup} 发现 {@link PassiveCollector}、去重、注入
 * {@link DataHandler}、绑定源→管线映射，并在服务变化时启动新增实例、停止已移除实例。
 * 这样 OSGi 安装/卸载、Spring Bean 增删、ObjectContext 注册都不需要改数据中台核心。</p>
 *
 * <h2>去重</h2>
 * <p>同一实现可能同时被「SPI 索引」「OSGi 服务」「Spring Bean」发现；按
 * {@code 实现类名#protocol} 去重，避免同一份数据被投递两次。</p>
 *
 * <h2>卸载</h2>
 * <p>{@link #refresh()} 发现某实例消失时先 {@code stop()} 再摘除，防止采集线程泄漏。
 * 宿主在 OSGi bundle 事件或配置变更后调用 {@link #refresh()} 即可。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class CollectorManager {

    /**
     * 服务查找器。
     */
    private final ServiceLookup lookup;

    /**
     * 当前已启动的采集器：去重键 → 实例。
     */
    private final Map<String, PassiveCollector> active = new ConcurrentHashMap<>();

    /**
     * 编程注册的采集器（需要构造参数、无法走无参 SPI 的实现）。
     */
    private final Map<String, PassiveCollector> manual = new ConcurrentHashMap<>();

    /**
     * 已启动的主动采集器：去重键 → 实例。
     *
     * <p>主动采集器只在编程注册时启动：它们通常需要脚本路径/连接串等配置，
     * 无参发现的实例没有配置，直接启动只会抛异常。</p>
     */
    private final Map<String, ActiveCollector> activeActives = new ConcurrentHashMap<>();

    /**
     * 编程注册的主动采集器。
     */
    private final Map<String, ActiveCollector> manualActives = new ConcurrentHashMap<>();

    /**
     * 源 → 管线映射。
     */
    private final Map<String, String> mappings = new ConcurrentHashMap<>();

    /**
     * 数据处理器。
     */
    private volatile DataHandler handler;

    /**
     * 运行标记。
     */
    private volatile boolean running;

    /**
     * 刷新重入保护。
     */
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    /**
     * 周期刷新线程（OSGi 后装/卸载自动对账）。
     */
    private ScheduledExecutorService refresher;

    /**
     * 是否自动刷新（默认 true）。
     */
    private volatile boolean autoRefresh = true;

    /**
     * 自动刷新间隔（毫秒，默认 5000）。
     */
    private volatile long refreshIntervalMillis = 5000L;

    /**
     * 构造管理器。
     *
     * @param lookup 服务查找器
     */
    public CollectorManager(ServiceLookup lookup) {
        this.lookup = lookup;
    }

    /**
     * 注入数据处理器。
     *
     * @param handler 处理器
     */
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    /**
     * 编程注册一个采集器（适用于需要构造参数的 Debezium/MQTT 实现）。
     *
     * <p>注册后由 {@link #refresh()} 统一起停；重复注册按 {@code 类名#protocol} 覆盖。</p>
     *
     * @param collector 采集器
     * @return this
     */
    public CollectorManager register(PassiveCollector collector) {
        if (collector != null) {
            manual.put(keyOf(collector), collector);
        }
        return this;
    }

    /**
     * 注销编程注册的采集器。
     *
     * @param collector 采集器
     * @return this
     */
    public CollectorManager unregister(PassiveCollector collector) {
        if (collector != null) {
            manual.remove(keyOf(collector));
        }
        return this;
    }

    /**
     * 编程注册一个主动采集器（如脚本采集器，需要脚本路径等配置）。
     *
     * <p>已在运行时立即启动；未运行则等 {@link #start()} 统一起停。</p>
     *
     * @param collector 主动采集器
     * @return this
     */
    public CollectorManager registerActive(ActiveCollector collector) {
        if (collector != null) {
            manualActives.put(keyOf(collector), collector);
            if (running) {
                startActive(collector);
            }
        }
        return this;
    }

    /**
     * 注销编程注册的主动采集器。
     *
     * @param collector 主动采集器
     * @return this
     */
    public CollectorManager unregisterActive(ActiveCollector collector) {
        if (collector == null) {
            return this;
        }
        String key = keyOf(collector);
        manualActives.remove(key);
        ActiveCollector current = activeActives.remove(key);
        if (current != null) {
            try {
                current.stop();
            } catch (Throwable t) {
                log.warn("[datalake-collector] 主动采集器停止失败: {}, {}", key, t.getMessage());
            }
        }
        return this;
    }

    /**
     * 绑定源到管线。
     *
     * @param source     源标识（表名 / topic）
     * @param pipelineId 管线标识
     * @return this
     */
    public CollectorManager bind(String source, String pipelineId) {
        if (source == null || source.isBlank() || pipelineId == null || pipelineId.isBlank()) {
            return this;
        }
        mappings.put(source, pipelineId);
        for (PassiveCollector collector : active.values()) {
            applyMappings(collector);
        }
        for (ActiveCollector collector : activeActives.values()) {
            try {
                collector.registerMapping(source, pipelineId);
            } catch (Throwable t) {
                log.warn("[datalake-collector] 主动采集器绑定失败: {}, {}", source, t.getMessage());
            }
        }
        return this;
    }

    /**
     * 注销源到管线的映射。
     *
     * <p>与 {@link #bind} 对称：管理器与已启动采集器两处都要摘除，
     * 只摘一处会出现「管理面看不到、采集器还在投」的不一致。</p>
     *
     * @param source 源标识
     * @return this
     */
    public CollectorManager unbind(String source) {
        if (source == null || source.isBlank()) {
            return this;
        }
        mappings.remove(source);
        for (PassiveCollector collector : active.values()) {
            try {
                collector.unregisterMapping(source);
            } catch (Throwable t) {
                log.warn("[datalake-collector] 注销映射失败: {}, {}", source, t.getMessage());
            }
        }
        for (ActiveCollector collector : activeActives.values()) {
            try {
                collector.unregisterMapping(source);
            } catch (Throwable t) {
                log.warn("[datalake-collector] 主动采集器注销映射失败: {}, {}", source, t.getMessage());
            }
        }
        return this;
    }

    /**
     * 当前源 → 管线映射快照。
     *
     * @return 不可变映射
     */
    public Map<String, String> mappings() {
        return Map.copyOf(mappings);
    }

    /**
     * 启动全部采集器。
     */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        refresh();
        startActives();
        if (autoRefresh) {
            refresher = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                Thread thread = new Thread(r, "datalake-collector-refresh");
                thread.setDaemon(true);
                return thread;
            });
            refresher.scheduleWithFixedDelay(this::refreshQuietly,
                    refreshIntervalMillis, refreshIntervalMillis, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * 停止全部采集器。
     */
    public synchronized void stop() {
        running = false;
        ScheduledExecutorService current = refresher;
        refresher = null;
        if (current != null) {
            current.shutdownNow();
        }
        for (PassiveCollector collector : active.values()) {
            stopQuietly(collector);
        }
        active.clear();
        for (ActiveCollector collector : activeActives.values()) {
            try {
                collector.stop();
            } catch (Throwable t) {
                log.warn("[datalake-collector] 主动采集器停止失败: {}", t.getMessage());
            }
        }
        activeActives.clear();
    }

    /**
     * 启动全部编程注册的主动采集器（已在运行的跳过）。
     */
    private void startActives() {
        for (ActiveCollector collector : manualActives.values()) {
            startActive(collector);
        }
    }

    /**
     * 启动单个主动采集器：注入处理器并补齐映射。
     *
     * @param collector 主动采集器
     */
    private void startActive(ActiveCollector collector) {
        if (collector == null) {
            return;
        }
        String key = keyOf(collector);
        if (activeActives.containsKey(key) && collector.isRunning()) {
            return;
        }
        try {
            if (handler != null) {
                collector.setHandler(handler);
            }
            for (Map.Entry<String, String> entry : mappings.entrySet()) {
                collector.registerMapping(entry.getKey(), entry.getValue());
            }
            collector.start(collector.defaultPort());
            activeActives.put(key, collector);
            log.info("[datalake-collector] 主动采集器已启动: {}", key);
        } catch (Throwable t) {
            log.warn("[datalake-collector] 主动采集器启动失败: {}, {}", key, t.getMessage());
        }
    }

    /**
     * 自动刷新开关（默认开启，5s 一轮，用于 OSGi 后装/卸载对账）。
     *
     * @param autoRefresh true 表示开启
     */
    public void setAutoRefresh(boolean autoRefresh) {
        this.autoRefresh = autoRefresh;
    }

    /**
     * 自动刷新间隔。
     *
     * @param millis 毫秒
     */
    public void setRefreshIntervalMillis(long millis) {
        this.refreshIntervalMillis = millis <= 0 ? 5000L : millis;
    }

    /**
     * 周期刷新（异常不终止调度）。
     */
    private void refreshQuietly() {
        try {
            refresh();
        } catch (Throwable t) {
            log.warn("[datalake-collector] 周期刷新异常: {}", t.getMessage());
        }
    }

    /**
     * 刷新采集器视图：启动新增、停止已移除。
     */
    public synchronized void refresh() {
        if (!running || lookup == null || !refreshing.compareAndSet(false, true)) {
            return;
        }
        try {
            List<PassiveCollector> discovered = lookup.getServices(PassiveCollector.class);
            Map<String, PassiveCollector> next = new LinkedHashMap<>();
            for (PassiveCollector collector : discovered) {
                if (collector == null) {
                    continue;
                }
                String key = keyOf(collector);
                if (next.putIfAbsent(key, collector) != null) {
                    // 重复实例：保留第一个，其余不启动
                    log.debug("[datalake-collector] 跳过重复采集器: {}", key);
                }
            }
            // 编程注册的实例优先（需要构造参数的实现走这里）
            for (PassiveCollector collector : manual.values()) {
                if (collector != null) {
                    next.putIfAbsent(keyOf(collector), collector);
                }
            }

            // 1. 停止并摘除已消失的实例
            for (Map.Entry<String, PassiveCollector> entry : active.entrySet()) {
                if (!next.containsKey(entry.getKey())) {
                    stopQuietly(entry.getValue());
                    active.remove(entry.getKey());
                    log.info("[datalake-collector] 采集器已移除: {}", entry.getKey());
                }
            }

            // 2. 启动新增实例
            for (Map.Entry<String, PassiveCollector> entry : next.entrySet()) {
                if (active.containsKey(entry.getKey())) {
                    continue;
                }
                PassiveCollector collector = entry.getValue();
                try {
                    if (handler != null) {
                        collector.setHandler(handler);
                    }
                    applyMappings(collector);
                    collector.start();
                    active.put(entry.getKey(), collector);
                    log.info("[datalake-collector] 采集器已启动: {}", entry.getKey());
                } catch (Exception e) {
                    log.error("[datalake-collector] 采集器启动失败: {}, {}",
                            entry.getKey(), e.getMessage(), e);
                }
            }
        } catch (Throwable t) {
            log.warn("[datalake-collector] 采集器刷新失败: {}", t.getMessage(), t);
        } finally {
            refreshing.set(false);
        }
    }

    /**
     * 应用源映射到采集器。
     *
     * @param collector 采集器
     */
    private void applyMappings(PassiveCollector collector) {
        for (Map.Entry<String, String> entry : mappings.entrySet()) {
            collector.registerMapping(entry.getKey(), entry.getValue());
        }
    }

    /**
     * 安静停止。
     *
     * @param collector 采集器
     */
    private static void stopQuietly(PassiveCollector collector) {
        try {
            collector.drain(2000L);
        } catch (Throwable t) {
            log.warn("[datalake-collector] 采集器排空异常: {}", t.getMessage());
        }
        try {
            collector.stop();
        } catch (Throwable t) {
            log.warn("[datalake-collector] 采集器停止异常: {}", t.getMessage());
        }
    }

    /**
     * 去重键。
     *
     * @param collector 采集器
     * @return 键
     */
    private static String keyOf(PassiveCollector collector) {
        return collector.getClass().getName() + "#" + collector.protocol();
    }

    /**
     * 主动采集器去重键。
     *
     * @param collector 主动采集器
     * @return 实现类名#协议名
     */
    private static String keyOf(ActiveCollector collector) {
        return collector.getClass().getName() + "#" + collector.protocol();
    }

    /**
     * 当前已启动的主动采集器快照。
     *
     * @return 主动采集器列表
     */
    public Collection<ActiveCollector> activeCollectors() {
        return List.copyOf(activeActives.values());
    }

    /**
     * 当前已启动的采集器快照。
     *
     * @return 采集器列表
     */
    public Collection<PassiveCollector> collectors() {
        return List.copyOf(active.values());
    }

    /**
     * 按协议取采集器。
     *
     * @param protocol 协议名
     * @return 采集器；不存在返回 null
     */
    public PassiveCollector get(String protocol) {
        for (PassiveCollector collector : active.values()) {
            if (collector.protocol().equalsIgnoreCase(protocol)) {
                return collector;
            }
        }
        return null;
    }

    /**
     * 是否运行中。
     *
     * @return true 表示已启动
     */
    public boolean isRunning() {
        return running;
    }
}
