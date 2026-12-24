package com.chua.common.support.task.lazy;

import java.time.Duration;

/**
 * Lazy 聚合任务构建器：配置事件插件、数据转换器、窗口参数与批次监听器。
 *
 * <p>通过 {@link TaskPortal#lazy(String)} / {@link TaskPortal#lazy()} 获取，
 * 最终调用 {@link #open()} 创建 {@link LazyTask}。</p>
 *
 * <pre>{@code
 * try (LazyTask task = TaskPortal.lazy("barrier-gate")
 *         .window(Duration.ofMillis(500))
 *         .onBatch((taskId, batch) -> save(batch))
 *         .open()) {
 *     task.add(rawJson);
 *     task.add(rawMap);
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class LazyTaskBuilder {

    /**
     * 事件插件名；null 表示按数据自动路由
     */
    final String pluginName;

    /**
     * 数据转换器名；null 表示按输入类型自动选择 map/json/bean
     */
    String converterName;

    /**
     * 窗口长度（毫秒）
     */
    long windowMillis = LazyTask.DEFAULT_WINDOW_MILLIS;

    /**
     * 窗口最大唯一记录数
     */
    int maxRecords = LazyTask.DEFAULT_MAX_RECORDS;

    /**
     * 是否开启自动窗口刷新；null 表示按是否配置监听器推导
     */
    Boolean autoFlush;

    /**
     * 任务标识；null 表示自动生成
     */
    String taskId;

    /**
     * 批次监听器
     */
    LazyBatchListener listener;

    /**
     * 包内构造。
     *
     * @param pluginName 事件插件名（null 表示自动路由）
     */
    LazyTaskBuilder(String pluginName) {
        this.pluginName = pluginName;
    }

    /**
     * 设置短窗口长度（必须大于 0，最小按 1ms 生效）。
     *
     * @param window 窗口时长
     * @return this
     */
    public LazyTaskBuilder window(Duration window) {
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("window 必须大于 0");
        }
        this.windowMillis = Math.max(1L, window.toMillis());
        return this;
    }

    /**
     * 设置短窗口长度（毫秒）。
     *
     * @param windowMillis 窗口毫秒数（必须大于 0）
     * @return this
     */
    public LazyTaskBuilder windowMillis(long windowMillis) {
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("windowMillis 必须大于 0");
        }
        this.windowMillis = windowMillis;
        return this;
    }

    /**
     * 指定数据转换插件名（如 {@code json}/{@code map}/{@code bean} 或自定义插件）；
     * 不设置或传空表示按输入类型自动选择。
     *
     * @param converterName 转换器名
     * @return this
     */
    public LazyTaskBuilder converter(String converterName) {
        this.converterName = converterName;
        return this;
    }

    /**
     * 设置窗口最大唯一记录数（必须大于 0）；达到上限后：有监听器时自动轮转输出旧批次，
     * 无监听器时抛出 {@link IllegalStateException} 提示调用方先 {@link LazyTask#flush()}。
     *
     * @param maxRecords 最大记录数
     * @return this
     */
    public LazyTaskBuilder maxRecords(int maxRecords) {
        if (maxRecords <= 0) {
            throw new IllegalArgumentException("maxRecords 必须大于 0");
        }
        this.maxRecords = maxRecords;
        return this;
    }

    /**
     * 显式开启/关闭定时窗口自动刷新；不设置时只要配置了 {@link #onBatch(LazyBatchListener)} 即自动开启。
     * 开启时窗口自首条记录起经过窗口时长后自动刷新并回调监听器。
     *
     * @param autoFlush 是否自动刷新窗口
     * @return this
     */
    public LazyTaskBuilder autoFlush(boolean autoFlush) {
        this.autoFlush = autoFlush;
        return this;
    }

    /**
     * 设置任务标识；不设置自动生成。
     *
     * @param taskId 任务标识
     * @return this
     */
    public LazyTaskBuilder taskId(String taskId) {
        this.taskId = taskId;
        return this;
    }

    /**
     * 配置批次监听器：每个非空输出批次回调一次（可同时用于手动 flush、缓冲轮转与定时窗口）。
     *
     * @param listener 批次监听器
     * @return this
     */
    public LazyTaskBuilder onBatch(LazyBatchListener listener) {
        this.listener = listener;
        return this;
    }

    /**
     * 创建并启动 Lazy 聚合任务。
     *
     * @return 任务实例
     */
    public LazyTask open() {
        return TaskPortal.open(this);
    }
}
