package com.chua.common.support.task.lazy;

import com.chua.common.support.spi.ServiceProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Lazy 聚合任务：在短时间窗口内接收高频原始数据，规范化为标准记录后按
 * 「id + event + 幂等键」去重，并按事件时间顺序输出唯一记录。
 *
 * <p>处理流水线：原始输入 → 数据转换插件（{@link LazyDataConverter}）→ 标准数据 →
 * 事件插件（{@link LazyEventPlugin}）→ 标准记录 → 当前窗口去重 / 排序 → 输出。</p>
 *
 * <p>窗口行为：</p>
 * <ul>
 *   <li>手动模式（默认，无 {@code onBatch}）：记录在窗口内累积，调用 {@link #flush()} 取回
 *       有序唯一记录并清空窗口；{@link #peek()} 可在不清空的情况下按需读取当前视图。</li>
 *   <li>自动窗口模式（配置了 {@link LazyBatchListener} 且开启 autoFlush）：窗口自首条记录起
 *       经过 {@link #windowMillis()} 后自动刷新并回调监听器；下一次 {@code add} 开启新窗口。</li>
 *   <li>缓冲达到 {@link #maxRecords()} 时：有监听器则自动轮转输出旧批次再接收新记录；
 *       无监听器则抛 {@link IllegalStateException} 提示先 {@link #flush()}，不静默丢数据。</li>
 * </ul>
 *
 * <p>线程安全：{@code add}/{@code flush}/{@code peek}/{@code close}/{@code stats} 均可在多线程调用；
 * 监听器在调用线程（手动/溢出）或调度线程（定时窗口）执行，且不持有内部锁。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class LazyTask implements AutoCloseable {

    /**
     * 默认短窗口长度（毫秒）
     */
    public static final long DEFAULT_WINDOW_MILLIS = 500L;

    /**
     * 默认窗口最大唯一记录数
     */
    public static final int DEFAULT_MAX_RECORDS = 10_000;

    /**
     * 日志
     */
    private static final Logger log = LoggerFactory.getLogger(LazyTask.class);

    /**
     * 共享窗口调度器（守护线程，仅在启用自动窗口时被触发）
     */
    private static final ScheduledThreadPoolExecutor SCHEDULER = createScheduler();

    /**
     * 任务标识
     */
    private final String taskId;

    /**
     * 显式事件插件；自动路由时为 null
     */
    private final LazyEventPlugin plugin;

    /**
     * 显式事件插件名（规范化后的注册名）；自动路由时为 null
     */
    private final String pluginName;

    /**
     * 显式数据转换器；自动选择时为 null
     */
    private final LazyDataConverter converter;

    /**
     * 显式数据转换器名（规范化后的注册名）；自动选择时为 null
     */
    private final String converterName;

    /**
     * 自动路由候选事件插件（仅自动模式初始化）
     */
    private final List<LazyEventPlugin> autoPlugins;

    /**
     * 自动模式内置转换器
     */
    private final LazyDataConverter mapConverter;

    /**
     * 自动模式 JSON 转换器
     */
    private final LazyDataConverter jsonConverter;

    /**
     * 自动模式 Bean 转换器
     */
    private final LazyDataConverter beanConverter;

    /**
     * 窗口长度（毫秒）
     */
    private final long windowMillis;

    /**
     * 窗口最大唯一记录数（<=0 表示不限制）
     */
    private final int maxRecords;

    /**
     * 是否启用定时窗口自动刷新
     */
    private final boolean autoFlush;

    /**
     * 批次监听器（可为 null）
     */
    private final LazyBatchListener listener;

    /**
     * 状态锁
     */
    private final Object lock = new Object();

    /**
     * 当前窗口：去重键 → 槽位（保持到达顺序）
     */
    private final Map<String, Slot> window = new LinkedHashMap<>();

    /**
     * 当前窗口定时任务
     */
    private ScheduledFuture<?> windowFuture;

    /**
     * 到达序号（用于同时间戳时稳定排序）
     */
    private long sequence;

    /**
     * 是否已关闭
     */
    private boolean closed;

    /**
     * 接收的原始输入条数
     */
    private long received;

    /**
     * 事件插件规范化出的记录条数
     */
    private long normalized;

    /**
     * 进入窗口的唯一记录条数
     */
    private long accepted;

    /**
     * 窗口内重复丢弃条数
     */
    private long duplicates;

    /**
     * 转换或规范化失败次数
     */
    private long failed;

    /**
     * 已输出记录条数
     */
    private long emitted;

    /**
     * 非空输出批次数
     */
    private long flushes;

    /**
     * 包内构造：由 {@link TaskPortal#open(LazyTaskBuilder)} 创建。
     *
     * @param taskId        任务标识
     * @param plugin        显式事件插件
     * @param pluginName    显式事件插件名
     * @param converter     显式数据转换器
     * @param converterName 显式数据转换器名
     * @param windowMillis  窗口长度（毫秒）
     * @param maxRecords    窗口最大唯一记录数
     * @param autoFlush     是否开启定时窗口刷新
     * @param listener      批次监听器
     */
    LazyTask(String taskId,
             LazyEventPlugin plugin,
             String pluginName,
             LazyDataConverter converter,
             String converterName,
             long windowMillis,
             int maxRecords,
             boolean autoFlush,
             LazyBatchListener listener) {
        this.taskId = taskId;
        this.plugin = plugin;
        this.pluginName = pluginName;
        this.converter = converter;
        this.converterName = converterName;
        this.autoPlugins = plugin == null ? loadAutoPlugins() : List.of();
        this.mapConverter = converter == null ? requireConverter("map") : null;
        this.jsonConverter = converter == null ? requireConverter("json") : null;
        this.beanConverter = converter == null ? requireConverter("bean") : null;
        this.windowMillis = windowMillis;
        this.maxRecords = maxRecords;
        this.autoFlush = autoFlush;
        this.listener = listener;
        if (autoFlush && listener == null) {
            throw new IllegalArgumentException("autoFlush=true 必须配置 onBatch 监听器");
        }
    }

    /**
     * 创建共享守护调度器。
     *
     * @return 调度器
     */
    private static ScheduledThreadPoolExecutor createScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "lazy-task-window");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /**
     * 加载自动路由候选插件。
     *
     * @return 插件列表
     */
    private static List<LazyEventPlugin> loadAutoPlugins() {
        ServiceProvider<LazyEventPlugin> provider = ServiceProvider.of(LazyEventPlugin.class);
        List<LazyEventPlugin> result = new ArrayList<>();
        for (String key : provider.getExtensions()) {
            LazyEventPlugin candidate = provider.getExtension(key);
            if (candidate != null) {
                result.add(candidate);
            }
        }
        return List.copyOf(result);
    }

    /**
     * 解析内置数据转换器。
     *
     * @param name 转换器名
     * @return 转换器
     */
    private static LazyDataConverter requireConverter(String name) {
        LazyDataConverter resolved = TaskPortal.resolveConverter(name);
        if (resolved == null) {
            throw new IllegalStateException("缺少内置 Lazy 数据转换器: " + name + "，可用: " + TaskPortal.converters());
        }
        return resolved;
    }

    /**
     * 提交一条原始输入（Map / JSON 字符串 / POJO Bean 或显式转换器可处理的数据）。
     *
     * <p>单条输入的处理失败（转换器或插件抛异常、插件未命中）不会中断任务，
     * 计入 {@link LazyTaskStats#failed()} 后跳过；{@code add} 在任务关闭后调用会抛
     * {@link IllegalStateException}。若批量输入包含多条标准数据，按顺序逐条进入窗口。</p>
     *
     * @param raw 原始输入，不可为 null
     * @return this，便于链式调用
     */
    public LazyTask add(Object raw) {
        Objects.requireNonNull(raw, "raw");
        synchronized (lock) {
            ensureOpenLocked();
        }
        long now = System.currentTimeMillis();
        List<LazyRecord> records = new ArrayList<>();
        int localFailed = 0;
        String resolvedConverter = converter != null ? converterName : null;
        try {
            LazyDataConverter target;
            if (converter != null) {
                target = converter;
            } else if (raw instanceof Map<?, ?>) {
                resolvedConverter = mapConverter.name();
                target = mapConverter;
            } else if (raw instanceof CharSequence || raw instanceof char[] || raw instanceof byte[]) {
                resolvedConverter = jsonConverter.name();
                target = jsonConverter;
            } else {
                resolvedConverter = beanConverter.name();
                target = beanConverter;
            }
            List<LazyStandardData> standards = target.convert(raw);
            if (standards != null) {
                for (LazyStandardData data : standards) {
                    if (data == null) {
                        continue;
                    }
                    try {
                        LazyEventPlugin targetPlugin = resolvePlugin(data);
                        if (targetPlugin == null) {
                            throw new IllegalArgumentException("没有已注册的 Lazy 事件插件支持该标准数据");
                        }
                        String activePlugin = plugin != null ? pluginName : targetPlugin.name();
                        LazyTaskContext context = new LazyTaskContext(taskId, activePlugin, resolvedConverter, now);
                        List<LazyRecord> normalizedRecords = targetPlugin.normalize(data, context);
                        if (normalizedRecords != null) {
                            for (LazyRecord record : normalizedRecords) {
                                if (record == null) {
                                    localFailed++;
                                } else {
                                    records.add(record);
                                }
                            }
                        }
                    } catch (RuntimeException ex) {
                        localFailed++;
                        log.debug("[lazy-task] 事件规范化失败 taskId={} plugin={} reason={}",
                                taskId, pluginName, ex.getMessage());
                    }
                }
            }
        } catch (RuntimeException ex) {
            localFailed++;
            log.debug("[lazy-task] 数据转换失败 taskId={} converter={} reason={}",
                    taskId, resolvedConverter, ex.getMessage());
        }

        List<List<LazyRecord>> rotated = null;
        synchronized (lock) {
            ensureOpenLocked();
            received++;
            normalized += records.size();
            failed += localFailed;
            for (LazyRecord record : records) {
                String key = record.dedupeKey();
                if (window.containsKey(key)) {
                    duplicates++;
                    continue;
                }
                if (maxRecords > 0 && window.size() >= maxRecords) {
                    if (listener == null) {
                        throw new IllegalStateException(
                                "LazyTask 窗口缓冲已满(" + maxRecords + ")，请先 flush(): " + taskId);
                    }
                    List<LazyRecord> batch = takeOrderedLocked();
                    if (rotated == null) {
                        rotated = new ArrayList<>(2);
                    }
                    rotated.add(batch);
                }
                window.put(key, new Slot(record, ++sequence));
                accepted++;
            }
            scheduleWindowLocked();
        }
        if (rotated != null) {
            for (List<LazyRecord> batch : rotated) {
                notifyListener(batch, false);
            }
        }
        return this;
    }

    /**
     * 结束当前窗口：输出按事件时间升序（同时间按到达顺序）排列的唯一记录并清空窗口。
     *
     * <p>配置了监听器时同步回调监听器，回调异常向调用方传播；窗口为空时返回空列表。</p>
     *
     * @return 有序唯一记录（不可变列表）
     */
    public List<LazyRecord> flush() {
        List<LazyRecord> batch;
        synchronized (lock) {
            ensureOpenLocked();
            batch = takeOrderedLocked();
        }
        if (listener != null) {
            notifyListener(batch, false);
        }
        return batch;
    }

    /**
     * 惰性读取当前窗口视图：按事件时间排序后的唯一记录，不清空窗口、不触发监听器。
     *
     * @return 有序唯一记录（不可变列表）
     */
    public List<LazyRecord> peek() {
        synchronized (lock) {
            ensureOpenLocked();
            return orderedLocked();
        }
    }

    /**
     * 当前窗口待输出记录数。
     *
     * @return 数量
     */
    public int pending() {
        synchronized (lock) {
            return window.size();
        }
    }

    /**
     * 统计快照。
     *
     * @return 统计
     */
    public LazyTaskStats stats() {
        synchronized (lock) {
            return new LazyTaskStats(received, normalized, accepted, duplicates,
                    failed, emitted, flushes, window.size());
        }
    }

    /**
     * 任务标识。
     *
     * @return 任务标识
     */
    public String taskId() {
        return taskId;
    }

    /**
     * 显式事件插件名；自动路由模式返回 null。
     *
     * @return 插件名或 null
     */
    public String pluginName() {
        return pluginName;
    }

    /**
     * 窗口长度（毫秒）。
     *
     * @return 毫秒
     */
    public long windowMillis() {
        return windowMillis;
    }

    /**
     * 窗口最大唯一记录数（<=0 表示不限制）。
     *
     * @return 上限
     */
    public int maxRecords() {
        return maxRecords;
    }

    /**
     * 任务是否已关闭。
     *
     * @return true 表示已关闭
     */
    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    /**
     * 关闭任务（幂等）：取消定时窗口；有监听器时把当前窗口剩余记录作为最后一批回调
     * （回调异常仅记录日志，不再抛出）；无监听器时直接丢弃未消费缓冲。
     */
    @Override
    public void close() {
        List<LazyRecord> batch = List.of();
        boolean notify = false;
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (listener != null) {
                batch = takeOrderedLocked();
                notify = !batch.isEmpty();
            } else {
                cancelWindowLocked();
                window.clear();
            }
            closed = true;
        }
        if (notify) {
            notifyListener(batch, true);
        }
    }

    /**
     * 自动路由：在自动插件列表中取首个 {@code supports} 命中的插件。
     *
     * @param data 标准数据
     * @return 插件；无命中返回 null
     */
    private LazyEventPlugin resolvePlugin(LazyStandardData data) {
        if (plugin != null) {
            return plugin;
        }
        for (LazyEventPlugin candidate : autoPlugins) {
            if (candidate.supports(data)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 取走并清空当前窗口的有序记录。
     *
     * @return 有序记录；窗口为空返回空列表
     */
    private List<LazyRecord> takeOrderedLocked() {
        cancelWindowLocked();
        if (window.isEmpty()) {
            return List.of();
        }
        List<LazyRecord> ordered = orderedLocked();
        window.clear();
        flushes++;
        emitted += ordered.size();
        return ordered;
    }

    /**
     * 构建当前窗口的有序快照（不清空）。
     *
     * @return 有序记录
     */
    private List<LazyRecord> orderedLocked() {
        if (window.isEmpty()) {
            return List.of();
        }
        List<Slot> slots = new ArrayList<>(window.values());
        slots.sort(Comparator.comparingLong((Slot slot) -> slot.record().timestamp())
                .thenComparingLong(Slot::sequence));
        List<LazyRecord> result = new ArrayList<>(slots.size());
        for (Slot slot : slots) {
            result.add(slot.record());
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 若尚未安排定时窗口则安排一次（窗口自首条记录起算，不因后续 add 顺延）。
     */
    private void scheduleWindowLocked() {
        if (!autoFlush || listener == null || closed || window.isEmpty() || windowFuture != null) {
            return;
        }
        windowFuture = SCHEDULER.schedule(this::flushFromTimer, windowMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * 取消当前窗口定时任务。
     */
    private void cancelWindowLocked() {
        ScheduledFuture<?> future = windowFuture;
        if (future != null) {
            future.cancel(false);
            windowFuture = null;
        }
    }

    /**
     * 定时窗口到期回调：输出并回调监听器（异常仅记录日志）。
     */
    private void flushFromTimer() {
        List<LazyRecord> batch;
        synchronized (lock) {
            windowFuture = null;
            if (closed) {
                return;
            }
            batch = takeOrderedLocked();
        }
        notifyListener(batch, true);
    }

    /**
     * 回调监听器；{@code timer=true} 时吞掉异常并记录错误日志。
     *
     * @param batch 批次
     * @param timer 是否定时窗口触发
     */
    private void notifyListener(List<LazyRecord> batch, boolean timer) {
        if (listener == null || batch.isEmpty()) {
            return;
        }
        try {
            listener.onBatch(taskId, batch);
        } catch (RuntimeException ex) {
            if (!timer) {
                throw ex;
            }
            log.error("[lazy-task] 窗口监听器执行失败 taskId={} batch={}", taskId, batch.size(), ex);
        }
    }

    /**
     * 关闭状态守卫。
     */
    private void ensureOpenLocked() {
        if (closed) {
            throw new IllegalStateException("LazyTask 已关闭: " + taskId);
        }
    }

    /**
     * 窗口槽位：记录 + 到达序号。
     *
     * @param record   标准记录
     * @param sequence 到达序号
     */
    private record Slot(LazyRecord record, long sequence) {
    }
}
