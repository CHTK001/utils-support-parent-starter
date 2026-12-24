package com.chua.common.support.task.lazy;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Task 门户：Lazy 聚合任务与插件发现的唯一入口。
 *
 * <p>插件分两类，均通过 {@code ServiceProvider} SPI 发现：</p>
 * <ul>
 *   <li>{@link LazyEventPlugin}：事件/设备领域插件（内置车闸 {@code barrier-gate}、
 *       门禁 {@code access-control}），负责把标准数据规范化为带 id、event、幂等键的记录；</li>
 *   <li>{@link LazyDataConverter}：数据转换插件（内置 {@code map}、{@code json}、{@code bean}），
 *       负责把传入的原始数据转成标准数据。</li>
 * </ul>
 *
 * <p>新增插件只需实现对应契约、标 {@code @Spi("name")} 并在消费方模块登记
 * {@code META-INF/extensions/<接口全限定名>} 索引，无需改动门户。</p>
 *
 * <pre>{@code
 * // 一次性聚合
 * List<LazyRecord> records = TaskPortal.aggregate("barrier-gate", raws);
 *
 * // 持续接收 + 自动窗口输出
 * try (LazyTask task = TaskPortal.lazy("access-control")
 *         .window(Duration.ofMillis(500))
 *         .onBatch((taskId, batch) -> persist(batch))
 *         .open()) {
 *     task.add(raw);
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class TaskPortal {

    /**
     * 自动任务标识序号
     */
    private static final AtomicLong TASK_SEQ = new AtomicLong();

    /**
     * 工具类禁止实例化。
     */
    private TaskPortal() {
    }

    /**
     * 创建指定事件插件的 Lazy 聚合任务构建器。
     *
     * @param pluginName 事件插件名（如 {@code barrier-gate}/{@code access-control}）
     * @return 构建器
     */
    public static LazyTaskBuilder lazy(String pluginName) {
        return new LazyTaskBuilder(pluginName);
    }

    /**
     * 创建自动路由事件插件的 Lazy 聚合任务构建器（按标准数据命中的首个插件处理）。
     *
     * @return 构建器
     */
    public static LazyTaskBuilder lazy() {
        return new LazyTaskBuilder(null);
    }

    /**
     * 一次性聚合：接收一批原始输入，立即输出当前窗口的有序唯一记录。
     *
     * @param pluginName 事件插件名
     * @param raws       原始输入集合（null 元素跳过）
     * @return 有序唯一记录
     */
    public static List<LazyRecord> aggregate(String pluginName, Collection<?> raws) {
        try (LazyTask task = lazy(pluginName).open()) {
            if (raws != null) {
                for (Object raw : raws) {
                    if (raw != null) {
                        task.add(raw);
                    }
                }
            }
            return task.flush();
        }
    }

    /**
     * 一次性聚合（可变参数入口）。
     *
     * @param pluginName 事件插件名
     * @param raws       原始输入
     * @return 有序唯一记录
     */
    public static List<LazyRecord> aggregate(String pluginName, Object... raws) {
        return aggregate(pluginName, raws == null ? List.of() : Arrays.asList(raws));
    }

    /**
     * 已注册的事件插件名（小写，去重）。
     *
     * @return 插件名集合
     */
    public static Set<String> plugins() {
        ServiceProvider<LazyEventPlugin> provider = ServiceProvider.of(LazyEventPlugin.class);
        Set<String> names = new LinkedHashSet<>();
        for (String key : provider.getExtensions()) {
            LazyEventPlugin plugin = provider.getExtension(key);
            if (plugin != null && plugin.name() != null && !plugin.name().isBlank()) {
                names.add(plugin.name().trim().toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(names);
    }

    /**
     * 已注册的数据转换器名（小写，去重）。
     *
     * @return 转换器名集合
     */
    public static Set<String> converters() {
        ServiceProvider<LazyDataConverter> provider = ServiceProvider.of(LazyDataConverter.class);
        Set<String> names = new LinkedHashSet<>();
        for (String key : provider.getExtensions()) {
            LazyDataConverter converter = provider.getExtension(key);
            if (converter != null && converter.name() != null && !converter.name().isBlank()) {
                names.add(converter.name().trim().toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(names);
    }

    /**
     * 事件插件是否已注册。
     *
     * @param name 插件名（不区分大小写）
     * @return true 表示可用
     */
    public static boolean pluginAvailable(String name) {
        return resolvePlugin(name) != null;
    }

    /**
     * 数据转换器是否已注册。
     *
     * @param name 转换器名（不区分大小写）
     * @return true 表示可用
     */
    public static boolean converterAvailable(String name) {
        return resolveConverter(name) != null;
    }

    /**
     * 按名解析事件插件（不区分大小写）。
     *
     * @param name 插件名
     * @return 插件实例；名称为空或未注册返回 null
     */
    static LazyEventPlugin resolvePlugin(String name) {
        String normalized = normalize(name);
        if (normalized == null) {
            return null;
        }
        return ServiceProvider.of(LazyEventPlugin.class).getExtension(normalized);
    }

    /**
     * 按名解析数据转换器（不区分大小写）。
     *
     * @param name 转换器名
     * @return 转换器实例；名称为空或未注册返回 null
     */
    static LazyDataConverter resolveConverter(String name) {
        String normalized = normalize(name);
        if (normalized == null) {
            return null;
        }
        return ServiceProvider.of(LazyDataConverter.class).getExtension(normalized);
    }

    /**
     * 包内创建任务：解析插件与转换器、推导默认参数。
     *
     * @param builder 构建器
     * @return 任务实例
     */
    static LazyTask open(LazyTaskBuilder builder) {
        Objects.requireNonNull(builder, "builder");
        String pluginName = normalize(builder.pluginName);
        LazyEventPlugin plugin = null;
        if (pluginName != null) {
            plugin = resolvePlugin(pluginName);
            if (plugin == null) {
                throw new IllegalArgumentException(
                        "未注册的 Lazy 事件插件: " + pluginName + "，可用: " + plugins());
            }
            pluginName = plugin.name();
        }
        String converterName = normalize(builder.converterName);
        LazyDataConverter converter = null;
        if (converterName != null) {
            converter = resolveConverter(converterName);
            if (converter == null) {
                throw new IllegalArgumentException(
                        "未注册的 Lazy 数据转换器: " + converterName + "，可用: " + converters());
            }
            converterName = converter.name();
        }
        boolean autoFlush = builder.autoFlush != null ? builder.autoFlush : builder.listener != null;
        if (autoFlush && builder.listener == null) {
            throw new IllegalArgumentException("autoFlush=true 必须配置 onBatch 监听器");
        }
        String taskId = normalize(builder.taskId);
        if (taskId == null) {
            String tag = pluginName == null ? "auto" : pluginName.toLowerCase(Locale.ROOT);
            taskId = "lazy-" + tag + "-" + TASK_SEQ.incrementAndGet();
        }
        return new LazyTask(taskId, plugin, pluginName, converter, converterName,
                builder.windowMillis, builder.maxRecords, autoFlush, builder.listener);
    }

    /**
     * 归一化名称：去首尾空白，空串返回 null。
     *
     * @param name 原始名称
     * @return 归一化名称或 null
     */
    private static String normalize(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
