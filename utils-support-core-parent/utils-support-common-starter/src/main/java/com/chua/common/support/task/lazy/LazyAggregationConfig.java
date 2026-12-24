package com.chua.common.support.task.lazy;

import java.lang.reflect.Array;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lazy 聚合任务的编排步骤配置：把插件、转换器、窗口参数与输入/输出选择器收敛成可复用对象，
 * 供 Flow / Pipeline / TaskRunner 等编排引擎的节点直接使用（也可从节点属性 Map 解析）。
 *
 * <p>支持的属性键（兼容驼峰与下划线）：</p>
 * <ul>
 *   <li>{@code plugin} / {@code eventPlugin} / {@code lazyPlugin}：事件插件名（缺省为空=自动路由）</li>
 *   <li>{@code converter} / {@code dataConverter}：数据转换器名（缺省为空=按输入类型自动选择）</li>
 *   <li>{@code windowMillis} / {@code windowMs} / {@code window}：短窗口（毫秒；字符串支持 {@code 500ms}/{@code 2s}，也可传 {@link Duration}）</li>
 *   <li>{@code maxRecords}：窗口最大唯一记录数</li>
 *   <li>{@code inputNode} / {@code input_node}：从编排前序节点输出取输入（Pipeline 节点输出 / TaskRunner 节点结果）</li>
 *   <li>{@code inputAttribute} / {@code input_attribute}：从上下文属性取输入</li>
 *   <li>{@code outputAttribute} / {@code output_attribute}：除写入当前数据外，额外写入上下文属性</li>
 * </ul>
 *
 * @param plugin          事件插件名（nullable，空=自动路由）
 * @param converter       数据转换器名（nullable，空=按输入类型自动选择）
 * @param windowMillis    短窗口毫秒数
 * @param maxRecords      窗口最大唯一记录数
 * @param inputNode       输入来源节点 ID（nullable）
 * @param inputAttribute  输入来源上下文属性名（nullable）
 * @param outputAttribute 输出写入的上下文属性名（nullable）
 * @author CH
 * @since 4.0.0.52
 */
public record LazyAggregationConfig(
        String plugin,
        String converter,
        long windowMillis,
        int maxRecords,
        String inputNode,
        String inputAttribute,
        String outputAttribute) {

    /**
     * 紧凑构造器：归一化空值并校验窗口参数。
     *
     * @param plugin          事件插件名
     * @param converter       数据转换器名
     * @param windowMillis    短窗口毫秒数
     * @param maxRecords      窗口最大唯一记录数
     * @param inputNode       输入来源节点 ID
     * @param inputAttribute  输入来源上下文属性名
     * @param outputAttribute 输出写入的上下文属性名
     */
    public LazyAggregationConfig {
        plugin = normalize(plugin);
        converter = normalize(converter);
        inputNode = normalize(inputNode);
        inputAttribute = normalize(inputAttribute);
        outputAttribute = normalize(outputAttribute);
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("windowMillis 必须大于 0");
        }
        if (maxRecords <= 0) {
            throw new IllegalArgumentException("maxRecords 必须大于 0");
        }
    }

    /**
     * 以默认窗口参数创建配置。
     *
     * @param plugin 事件插件名（可为空=自动路由）
     * @return 配置
     */
    public static LazyAggregationConfig of(String plugin) {
        return new LazyAggregationConfig(plugin, null,
                LazyTask.DEFAULT_WINDOW_MILLIS, LazyTask.DEFAULT_MAX_RECORDS, null, null, null);
    }

    /**
     * 从编排节点属性 Map 解析配置（缺省字段取默认值）。
     *
     * @param props 属性 Map，可为 null
     * @return 配置
     */
    public static LazyAggregationConfig fromMap(Map<String, Object> props) {
        Map<String, Object> values = props == null ? Collections.emptyMap() : props;
        String plugin = firstText(values, "plugin", "eventPlugin", "lazyPlugin");
        String converter = firstText(values, "converter", "dataConverter");
        long windowMillis = parseWindow(firstValue(values, "windowMillis", "windowMs", "window"));
        int maxRecords = parsePositiveInt(firstValue(values, "maxRecords"), LazyTask.DEFAULT_MAX_RECORDS, "maxRecords");
        String inputNode = firstText(values, "inputNode", "input_node");
        String inputAttribute = firstText(values, "inputAttribute", "input_attribute");
        String outputAttribute = firstText(values, "outputAttribute", "output_attribute");
        return new LazyAggregationConfig(plugin, converter, windowMillis, maxRecords,
                inputNode, inputAttribute, outputAttribute);
    }

    /**
     * 生成对应的 LazyTask 构建器（窗口、上限、插件与转换器已填充；监听器由调用方决定是否设置）。
     *
     * @return 构建器
     */
    public LazyTaskBuilder builder() {
        LazyTaskBuilder builder = TaskPortal.lazy(plugin).windowMillis(windowMillis).maxRecords(maxRecords);
        if (converter != null) {
            builder.converter(converter);
        }
        return builder;
    }

    /**
     * 一次性执行聚合：把输入展开为原始条目逐条交给任务，flush 后返回有序唯一记录并关闭任务。
     *
     * <p>输入展开规则：null 视为空；{@link Collection}/{@link Iterable}/数组（含基本类型数组）
     * 按元素逐条提交；{@link Map}、文本、Bean 作为单条原始输入提交（JSON 数组文本由 json 转换器展开）。</p>
     *
     * @param input 编排上下文传入的数据
     * @return 有序唯一记录
     */
    public List<LazyRecord> aggregate(Object input) {
        List<Object> items = flatten(input);
        try (LazyTask task = builder().open()) {
            for (Object item : items) {
                if (item != null) {
                    task.add(item);
                }
            }
            return task.flush();
        }
    }

    /**
     * 展开输入为待提交条目列表。
     *
     * @param input 输入
     * @return 条目列表
     */
    private static List<Object> flatten(Object input) {
        if (input == null) {
            return List.of();
        }
        if (input instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (input instanceof Iterable<?> iterable) {
            List<Object> items = new ArrayList<>();
            for (Object item : iterable) {
                items.add(item);
            }
            return items;
        }
        if (input.getClass().isArray()) {
            int length = Array.getLength(input);
            List<Object> items = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                items.add(Array.get(input, i));
            }
            return items;
        }
        return List.of(input);
    }

    /**
     * 解析窗口时长：数字视为毫秒；Duration 直接取毫秒；字符串支持 {@code ms}/{@code s} 后缀与纯数字。
     *
     * @param raw 原始值
     * @return 毫秒数
     */
    private static long parseWindow(Object raw) {
        if (raw == null) {
            return LazyTask.DEFAULT_WINDOW_MILLIS;
        }
        if (raw instanceof Duration duration) {
            long millis = duration.toMillis();
            if (duration.isZero() || duration.isNegative() || millis <= 0) {
                throw new IllegalArgumentException("window 必须大于 0");
            }
            return millis;
        }
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value <= 0) {
                throw new IllegalArgumentException("windowMillis 必须大于 0: " + raw);
            }
            return value;
        }
        String text = String.valueOf(raw).trim().toLowerCase(java.util.Locale.ROOT);
        if (text.isEmpty()) {
            return LazyTask.DEFAULT_WINDOW_MILLIS;
        }
        long multiplier = 1L;
        if (text.endsWith("ms")) {
            text = text.substring(0, text.length() - 2).trim();
        } else if (text.endsWith("s")) {
            text = text.substring(0, text.length() - 1).trim();
            multiplier = 1000L;
        }
        try {
            long value = Long.parseLong(text) * multiplier;
            if (value <= 0) {
                throw new IllegalArgumentException("windowMillis 必须大于 0: " + raw);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("无法解析 window 配置: " + raw, ex);
        }
    }

    /**
     * 解析正整数配置。
     *
     * @param raw          原始值
     * @param defaultValue 缺省值
     * @param key          配置键（用于错误信息）
     * @return 解析结果
     */
    private static int parsePositiveInt(Object raw, int defaultValue, String key) {
        if (raw == null) {
            return defaultValue;
        }
        int value;
        if (raw instanceof Number number) {
            value = number.intValue();
        } else {
            try {
                value = Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("无法解析 " + key + " 配置: " + raw, ex);
            }
        }
        if (value <= 0) {
            throw new IllegalArgumentException(key + " 必须大于 0: " + raw);
        }
        return value;
    }

    /**
     * 取首个非空原始值。
     *
     * @param values 属性 Map
     * @param keys   候选键
     * @return 原始值或 null
     */
    private static Object firstValue(Map<String, Object> values, String... keys) {
        for (String key : keys) {
            Object value = values.get(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /**
     * 取首个非空文本。
     *
     * @param values 属性 Map
     * @param keys   候选键
     * @return 文本或 null
     */
    private static String firstText(Map<String, Object> values, String... keys) {
        Object value = firstValue(values, keys);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * 归一化文本：去首尾空白，空串返回 null。
     *
     * @param value 原始文本
     * @return 归一化文本或 null
     */
    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
