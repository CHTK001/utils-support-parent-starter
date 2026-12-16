package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.reflection.ReflectUtils;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * HTTP 数据格式转换器：只负责参数编码、行值归一与实体映射。
 *
 * <p>不发网络请求、不解析信封。参数值统一转成 JSON 可携带的基础类型；
 * 行值在映射实体前先做类型归一，避免 JSON 数字默认 `Integer/Double` 与实体字段类型不一致。</p>
 */
public final class HttpDataConverter {

    private HttpDataConverter() {
    }

    /**
     * 把单个绑定值转成 JSON 线缆值。
     *
     * @param value 原始绑定值（可空）
     * @return 线缆值（null / Boolean / Number / String / List / Map）
     */
    public static Object toWireValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof UUID uuid) {
            return uuid.toString();
        }
        if (value instanceof byte[] bytes) {
            Map<String, Object> tagged = Wraps.linkedMap();
            tagged.put("$bytes", Base64.getEncoder().encodeToString(bytes));
            return tagged;
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate().toString();
        }
        if (value instanceof java.sql.Time t) {
            return t.toLocalTime().toString();
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toString();
        }
        if (value instanceof LocalDate || value instanceof LocalDateTime || value instanceof OffsetDateTime) {
            return value.toString();
        }
        if (value instanceof Date date) {
            return date.toInstant().toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = Wraps.linkedMap();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), toWireValue(e.getValue()));
            }
            return out;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> out = new ArrayList<>();
            for (Object item : iterable) {
                out.add(toWireValue(item));
            }
            return out;
        }
        if (value.getClass().isArray()) {
            List<Object> out = new ArrayList<>();
            int len = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < len; i++) {
                out.add(toWireValue(java.lang.reflect.Array.get(value, i)));
            }
            return out;
        }
        return String.valueOf(value);
    }

    /**
     * 把绑定参数列表逐个转成线缆值。
     */
    public static List<Object> toWireParams(List<Object> params) {
        List<Object> out = new ArrayList<>(params == null ? 0 : params.size());
        if (params != null) {
            for (Object p : params) {
                out.add(toWireValue(p));
            }
        }
        return out;
    }

    /**
     * 把行值归一到实体字段类型（数字/布尔/时间的字符串形态统一收口）。
     *
     * @param value 原始行值
     * @param targetType 目标字段类型
     * @return 归一值；无法转换时原样返回，交由反射赋值抛错
     */
    public static Object normalizeValue(Object value, Class<?> targetType) {
        if (value == null || targetType == null || targetType == Object.class) {
            return value;
        }
        if (targetType.isInstance(value)) {
            return value;
        }
        if (value instanceof Map<?, ?> map && map.containsKey("$bytes")) {
            Object b64 = map.get("$bytes");
            if (b64 instanceof String s) {
                return Base64.getDecoder().decode(s);
            }
        }
        if (targetType == String.class) {
            return String.valueOf(value);
        }
        if (value instanceof Number n) {
            return fromNumber(n, targetType);
        }
        if (value instanceof String s) {
            return fromString(s.trim(), targetType, value);
        }
        if ((targetType == boolean.class || targetType == Boolean.class) && value instanceof Boolean b) {
            return b;
        }
        return value;
    }

    private static Object fromNumber(Number n, Class<?> targetType) {
        if (targetType == int.class || targetType == Integer.class) {
            return n.intValue();
        }
        if (targetType == long.class || targetType == Long.class) {
            return n.longValue();
        }
        if (targetType == double.class || targetType == Double.class) {
            return n.doubleValue();
        }
        if (targetType == float.class || targetType == Float.class) {
            return n.floatValue();
        }
        if (targetType == short.class || targetType == Short.class) {
            return n.shortValue();
        }
        if (targetType == byte.class || targetType == Byte.class) {
            return n.byteValue();
        }
        if (targetType == BigDecimal.class) {
            return new BigDecimal(n.toString());
        }
        if (targetType == BigInteger.class) {
            return BigInteger.valueOf(n.longValue());
        }
        if (targetType == boolean.class || targetType == Boolean.class) {
            return n.longValue() != 0L;
        }
        return n;
    }

    private static Object fromString(String s, Class<?> targetType, Object original) {
        try {
            if (targetType == int.class || targetType == Integer.class) {
                return Integer.valueOf(s);
            }
            if (targetType == long.class || targetType == Long.class) {
                return Long.valueOf(s);
            }
            if (targetType == double.class || targetType == Double.class) {
                return Double.valueOf(s);
            }
            if (targetType == float.class || targetType == Float.class) {
                return Float.valueOf(s);
            }
            if (targetType == short.class || targetType == Short.class) {
                return Short.valueOf(s);
            }
            if (targetType == byte.class || targetType == Byte.class) {
                return Byte.valueOf(s);
            }
            if (targetType == BigDecimal.class) {
                return new BigDecimal(s);
            }
            if (targetType == BigInteger.class) {
                return new BigInteger(s);
            }
            if (targetType == boolean.class || targetType == Boolean.class) {
                String low = s.toLowerCase(Locale.ROOT);
                if (low.equals("true") || low.equals("1") || low.equals("y") || low.equals("yes")) {
                    return Boolean.TRUE;
                }
                if (low.equals("false") || low.equals("0") || low.equals("n") || low.equals("no")) {
                    return Boolean.FALSE;
                }
                return original;
            }
            if (targetType == LocalDate.class) {
                return LocalDate.parse(s);
            }
            if (targetType == LocalDateTime.class) {
                try {
                    return LocalDateTime.parse(s);
                } catch (Exception e) {
                    return LocalDateTime.parse(s.replace(' ', 'T'));
                }
            }
            if (targetType == java.sql.Date.class) {
                return java.sql.Date.valueOf(s.length() >= 10 ? s.substring(0, 10) : s);
            }
            if (targetType == java.sql.Timestamp.class) {
                try {
                    return java.sql.Timestamp.valueOf(s);
                } catch (Exception e) {
                    return java.sql.Timestamp.valueOf(s.replace('T', ' '));
                }
            }
            if (targetType == UUID.class) {
                return UUID.fromString(s);
            }
            if (targetType.isEnum()) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object v = Enum.valueOf((Class) targetType, s);
                return v;
            }
            if (targetType == byte[].class) {
                return Base64.getDecoder().decode(s);
            }
        } catch (Exception ignored) {
            return original;
        }
        return original;
    }

    /**
     * 把一行 `Map` 映射到实体对象：按列名找字段（原样 → 小写 → 下划线转驼峰），值先归一再赋值。
     *
     * @param row 行数据
     * @param rowType 实体类型
     * @return 实体实例
     */
    public static <T> T toEntity(Map<String, Object> row, Class<T> rowType) {
        T instance = ReflectUtils.instantiate(rowType);
        if (row == null || row.isEmpty()) {
            return instance;
        }
        Map<String, Field> fields = fieldIndex(rowType);
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            Field field = findField(fields, e.getKey());
            if (field == null) {
                continue;
            }
            Object converted = normalizeValue(e.getValue(), field.getType());
            try {
                ReflectUtils.setAccessibleAccessible(field);
                field.set(instance, converted);
            } catch (Exception ignored) {
                // 单列映射失败不吞整行：其余列照常落值，失败列留空交由调用方校验
            }
        }
        return instance;
    }

    private static Map<String, Field> fieldIndex(Class<?> type) {
        Map<String, Field> out = new LinkedHashMap<>();
        Class<?> c = type;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                out.putIfAbsent(f.getName().toLowerCase(Locale.ROOT), f);
            }
            c = c.getSuperclass();
        }
        return out;
    }

    private static Field findField(Map<String, Field> fields, String column) {
        if (column == null) {
            return null;
        }
        String lower = column.toLowerCase(Locale.ROOT);
        Field direct = fields.get(lower);
        if (direct != null) {
            return direct;
        }
        // 字段索引键是「字段名小写」，列名转驼峰后必须再小写才能命中（userId -> userid），
        // 否则 user_id / USER_ID 一律映射失败且不报错（静默留空）。
        String camel = toCamel(lower);
        return fields.get(camel.toLowerCase(Locale.ROOT));
    }

    static String toCamel(String snake) {
        StringBuilder sb = new StringBuilder(snake.length());
        boolean upper = false;
        for (int i = 0; i < snake.length(); i++) {
            char ch = snake.charAt(i);
            if (ch == '_') {
                upper = true;
            } else if (upper) {
                sb.append(Character.toUpperCase(ch));
                upper = false;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
