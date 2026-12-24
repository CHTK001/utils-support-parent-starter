package com.chua.common.support.task.lazy;

import java.util.Map;

/**
 * Lazy 聚合任务的标准数据载体：数据转换插件（{@link LazyDataConverter}）的输出，
 * 也是事件插件（{@link LazyEventPlugin}）的输入。
 *
 * <p>只承载「标准字段 Map」：字段名统一为字符串键，值保持原始类型（字符串/数字/对象），
 * 不在此处推断业务语义；{@code id}、{@code event}、幂等键的判定由事件插件负责。</p>
 *
 * @param fields 标准字段（不可变副本，允许 null 值）
 * @author CH
 * @since 4.0.0.52
 */
public record LazyStandardData(Map<String, Object> fields) {

    /**
     * 紧凑构造器：防御性拷贝并过滤 null 键。
     *
     * @param fields 标准字段
     */
    public LazyStandardData {
        Map<String, Object> copy = new java.util.LinkedHashMap<>();
        if (fields != null) {
            fields.forEach((key, value) -> {
                if (key != null) {
                    copy.put(key, value);
                }
            });
        }
        fields = java.util.Collections.unmodifiableMap(copy);
    }

    /**
     * 由字段 Map 创建标准数据。
     *
     * @param fields 字段 Map，可为 null
     * @return 标准数据
     */
    public static LazyStandardData of(Map<String, Object> fields) {
        return new LazyStandardData(fields);
    }

    /**
     * 读取字段原始值。
     *
     * @param key 字段名
     * @return 字段值；不存在返回 null
     */
    public Object get(String key) {
        return key == null ? null : fields.get(key);
    }

    /**
     * 是否包含指定字段。
     *
     * @param key 字段名
     * @return true 表示存在该键
     */
    public boolean contains(String key) {
        return key != null && fields.containsKey(key);
    }

    /**
     * 按候选字段名顺序取第一个非空文本。
     *
     * @param keys 候选字段名
     * @return 去除首尾空白后的文本；全部为空返回 null
     */
    public String getString(String... keys) {
        if (keys == null) {
            return null;
        }
        for (String key : keys) {
            Object value = get(key);
            if (value != null) {
                String text = String.valueOf(value).trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return null;
    }

    /**
     * 按候选字段名顺序取第一个可解析为数字的值。
     *
     * @param keys 候选字段名
     * @return 数字；不存在或不可解析返回 null
     */
    public Long getLong(String... keys) {
        if (keys == null) {
            return null;
        }
        for (String key : keys) {
            Object value = get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value != null) {
                try {
                    return Long.parseLong(String.valueOf(value).trim());
                } catch (NumberFormatException ignored) {
                    // 继续尝试下一个候选字段
                }
            }
        }
        return null;
    }
}
