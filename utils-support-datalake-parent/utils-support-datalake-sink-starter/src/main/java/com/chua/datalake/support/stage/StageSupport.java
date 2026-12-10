package com.chua.datalake.support.stage;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 处理段实现的公共参数解析工具。
 *
 * <p>DSL 的处理器条目是 {@code Map<String,Object>}，YAML/JSON 反序列化后数字可能是
 * Integer/Long/Double 的任意一种，布尔可能是 Boolean 或字符串，因此统一在这里收敛，
 * 避免每个实现各写一套易错的强转。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class StageSupport {

    private StageSupport() {
    }

    /**
     * 读取字符串参数，缺省或空白时返回默认值。
     *
     * @param config       处理器参数
     * @param key          参数名
     * @param defaultValue 默认值
     * @return 参数值
     */
    public static String str(Map<String, Object> config, String key, String defaultValue) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? defaultValue : text;
    }

    /**
     * 读取布尔参数，支持 Boolean 与 {@code "true"/"false"} 字符串。
     *
     * @param config       处理器参数
     * @param key          参数名
     * @param defaultValue 默认值
     * @return 参数值
     */
    public static boolean bool(Map<String, Object> config, String key, boolean defaultValue) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    /**
     * 读取列表参数，非集合值按单元素列表处理，缺省返回空列表。
     *
     * @param config 处理器参数
     * @param key    参数名
     * @return 参数列表
     */
    public static List<Object> list(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Collection) {
            return List.copyOf((Collection<?>) value);
        }
        if (value == null) {
            return List.of();
        }
        return List.of(value);
    }

    /**
     * 读取嵌套 Map 参数，类型不匹配时返回空 Map。
     *
     * @param config 处理器参数
     * @param key    参数名
     * @return 嵌套参数
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Map) {
            return (Map<String, Object>) value;
        }
        return Map.of();
    }

    /**
     * 按点号路径读取嵌套字段，如 {@code user.name}。
     *
     * <p>路径中任一层不是 Map 或不存在时返回 null，不抛异常——过滤/清洗遇到的
     * 是脏数据而不是编程错误，不能让单条坏数据打断整条管线。</p>
     *
     * @param root 根 Map
     * @param path 点号路径，可为单层字段名
     * @return 字段值，缺失返回 null
     */
    public static Object resolve(Map<String, Object> root, String path) {
        if (root == null || path == null || path.isBlank()) {
            return null;
        }
        Object current = root;
        for (String segment : path.split("\\.")) {
            if (!(current instanceof Map)) {
                return null;
            }
            current = ((Map<?, ?>) current).get(segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    /**
     * 判定空值：null、空字符串、全空白字符串、空集合、空数组。
     *
     * @param value 待判定值
     * @return true 表示空
     */
    public static boolean isEmptyValue(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof CharSequence) {
            return value.toString().isBlank();
        }
        if (value instanceof Collection) {
            return ((Collection<?>) value).isEmpty();
        }
        if (value instanceof Map) {
            return ((Map<?, ?>) value).isEmpty();
        }
        if (value.getClass().isArray()) {
            return java.lang.reflect.Array.getLength(value) == 0;
        }
        return false;
    }
}
