package com.chua.datasource.support.engine;

import com.chua.common.support.annotation.ColumnIgnore;
import com.chua.common.support.collection.ConcurrentReferenceHashMap;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.annotation.TableName;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 结果集列名 → 实体字段的绑定规则，<b>同时是注解驱动的对象映射入口</b>。
 *
 * <p>这是 JDBC / R2DBC / HTTP 三条链路唯一的字段绑定入口，集中在此的原因是一次真实缺陷：
 * {@link JdbcReactorEngine} 早期只按「列名原样 + 下划线转驼峰」做精确查找，
 * 而 H2/PostgreSQL/Oracle 默认返回 <b>全大写</b>列标签（{@code ID}/{@code NAME}），
 * 精确查找必然失败——表现为「查询成功但实体字段全是 null」。
 * 两处各写一份映射逻辑时，这种修正只会落到其中一条链路上。</p>
 *
 * <p><b>注解优先（与 MyBatis-Plus 实体同一套注解）</b>：</p>
 * <ul>
 *   <li>{@code @TableName}（utils 自有，或 MyBatis-Plus 同名注解，反射读取）
 *       → {@link #annotatedTableName(Class)}，实体类名不再决定表名；</li>
 *   <li>{@code @TableField("col")} / {@code @TableId("col")}（MyBatis-Plus，反射读取）
 *       → {@link #columnOf(Field)}，字段名与列名可以完全不同；</li>
 *   <li>{@code @TableField(exist = false)} / utils {@link ColumnIgnore}
 *       → 该字段既不参与读映射也不参与写映射。</li>
 * </ul>
 * <p>MyBatis-Plus 注解是 <b>可选依赖</b>：按 FQN 反射加载，类不在 classpath 时整条注解规则自然跳过，
 * 不影响纯 utils 注解与四层名称匹配。</p>
 *
 * <p>名称匹配顺序（注解未命中时，每一层都遍历父类，命中即返回）：</p>
 * <ol>
 *   <li>注解声明的列名（{@code @TableField}/{@code @TableId}）</li>
 *   <li>列名原样 —— 覆盖 MySQL 返回小写标签的场景</li>
 *   <li>全小写 —— 覆盖 H2/PostgreSQL/Oracle 大写标签</li>
 *   <li>下划线转驼峰 —— {@code user_name} → {@code userName}</li>
 *   <li>忽略大小写与下划线的宽松匹配 —— {@code DEPT_ID} → {@code deptId}</li>
 * </ol>
 *
 * <p><b>性能口径</b>：本方法在结果集逐行逐列的循环里执行，属于最热路径。
 * 早期实现每个单元格都要构造候选名数组、做大小写/驼峰/去下划线归一化，
 * 并沿继承链用「抛 {@code NoSuchFieldException}」的方式试探字段，
 * 宽松匹配还要克隆整张 {@code getDeclaredFields()} 表——一次万行查询
 * 可能产生百万级临时对象与异常。现改为按「实体类 + 列标签」缓存解析结果：
 * 同一结果集的列标签逐行重复，首次解析后每格只剩一次哈希查找与一次字段写入；
 * 无对应字段的辅助列（如 {@code ROW_NUM}）以哨兵做负缓存，不再反复解析。
 * 缓存键对类用软引用持有，类随类加载器回收后缓存项可被 JVM 自然释放。</p>
 *
 * @author CH
 * @since 4.0.0.50
 */
public final class EntityFieldMapper {

    /**
     * 「该列名没有对应字段」的负缓存哨兵：区分「尚未解析」与「解析过、确无字段」，
     * 避免辅助列每个单元格都重走一遍四层查找。
     */
    private static final Object MISSING = new Object();

    /**
     * 绑定缓存：实体类 → (结果集列标签 → 字段或 {@link #MISSING})。
     */
    private static final Map<Class<?>, Map<String, Object>> BINDINGS = new ConcurrentReferenceHashMap<>();

    /**
     * 注解列名索引：实体类 → (小写列名 → 字段)，只放「注解显式给了列名」的字段。
     */
    private static final Map<Class<?>, Map<String, Field>> ANNOTATED_COLUMNS = new ConcurrentReferenceHashMap<>();

    /**
     * 持久字段缓存：已剔除 {@code @ColumnIgnore} 与 {@code @TableField(exist=false)}。
     */
    private static final Map<Class<?>, List<Field>> PERSISTENT_FIELDS = new ConcurrentReferenceHashMap<>();

    /**
     * 注解表名缓存：值可能是 String 或 {@link #MISSING}。
     */
    private static final Map<Class<?>, Object> TABLE_NAMES = new ConcurrentReferenceHashMap<>();

    /** MyBatis-Plus 表名注解 FQN（可选依赖，反射读取）。 */
    private static final String MP_TABLE_NAME = "com.baomidou.mybatisplus.annotation.TableName";
    /** MyBatis-Plus 主键注解 FQN（可选依赖，反射读取）。 */
    private static final String MP_TABLE_ID = "com.baomidou.mybatisplus.annotation.TableId";
    /** MyBatis-Plus 字段注解 FQN（可选依赖，反射读取）。 */
    private static final String MP_TABLE_FIELD = "com.baomidou.mybatisplus.annotation.TableField";

    /** 已加载的注解类缓存；加载失败用 {@code Void.class} 占位，避免重复探测。 */
    private static volatile Class<? extends Annotation> mpTableNameClass;
    private static volatile Class<? extends Annotation> mpTableIdClass;
    private static volatile Class<? extends Annotation> mpTableFieldClass;

    /**
     * 工具类，禁止实例化。
     */
    private EntityFieldMapper() {
    }

    // ==================== 读：行 → 实体 ====================

    /**
     * 把结果集的一列写入实体属性。
     *
     * <p>列名匹配不到任何字段时静默跳过：结果集可能带有 {@code ROW_NUM} 之类的辅助列，
     * 实体没有对应属性是正常情况，不应让整条查询失败。
     * 基本类型字段遇到 {@code null} 时直接跳过，避免拆箱 NPE。</p>
     *
     * @param instance   目标实体实例
     * @param columnName 结果集列标签
     * @param value      列值，可为 null
     */
    public static void setFieldValue(Object instance, String columnName, Object value) {
        if (instance == null || StringUtils.isEmpty(columnName)) {
            return;
        }
        Field field = fieldFor(instance.getClass(), columnName);
        if (field == null) {
            return;
        }
        if (field.getType().isPrimitive() && value == null) {
            return;
        }
        // 复用转换器完成类型转换（如 Oracle NUMBER → BigDecimal 赋给 Long 字段）
        Object converted = Converter.convertIfNecessary(value, field.getType());
        if (converted != null) {
            ReflectUtils.setField(instance, field.getName(), converted);
        }
    }

    /**
     * 取「实体类 + 列标签」对应的字段（注解列名优先，其次四层名称匹配）。
     *
     * @param entityClass 实体类
     * @param columnName  结果集列标签
     * @return 匹配字段，无对应字段返回 null
     */
    public static Field fieldFor(Class<?> entityClass, String columnName) {
        if (entityClass == null || StringUtils.isEmpty(columnName)) {
            return null;
        }
        Map<String, Object> bindings = BINDINGS.computeIfAbsent(entityClass, k -> new ConcurrentHashMap<>(32));
        Object cached = bindings.get(columnName);
        if (cached != null) {
            return cached == MISSING ? null : (Field) cached;
        }
        Field resolved = resolveField(entityClass, columnName);
        // 并发下重复解析结果确定，put 互相覆盖无副作用
        bindings.put(columnName, resolved == null ? MISSING : resolved);
        return resolved;
    }

    /**
     * 把一行 Map 映射成实体对象（注解列名优先，类型经 {@link Converter} 归一）。
     *
     * <p>{@code null} 列值直接跳过：与 JDBC 路径一致，让字段保持默认值／对象类型的 null，
     * 也避免基本类型字段被 {@code null} 拆箱。</p>
     *
     * @param row     行数据
     * @param rowType 实体类型
     * @param <T>     实体泛型
     * @return 实体实例
     */
    public static <T> T toEntity(Map<String, Object> row, Class<T> rowType) {
        T instance = ReflectUtils.instantiate(rowType);
        if (row == null || row.isEmpty()) {
            return instance;
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            Field field = fieldFor(rowType, e.getKey());
            if (field == null) {
                continue;
            }
            Object converted = Converter.convertIfNecessary(e.getValue(), field.getType());
            if (converted == null) {
                continue;
            }
            try {
                ReflectUtils.setField(instance, field.getName(), converted);
            } catch (Exception ignored) {
                // 单列映射失败不吞整行：其余列照常落值，失败列留空交由调用方校验
            }
        }
        return instance;
    }

    // ==================== 写：实体 → 列 ====================

    /**
     * 取字段对应的数据库列名：MyBatis-Plus {@code @TableField}/{@code @TableId} 优先，否则用字段名。
     *
     * @param field 字段
     * @return 列名（非空）
     */
    public static String columnOf(Field field) {
        String annotated = annotatedColumnOf(field);
        return annotated != null ? annotated : field.getName();
    }

    /**
     * 取实体的持久字段列表（已剔除 {@code @ColumnIgnore} 与 {@code @TableField(exist=false)}）。
     *
     * @param type 实体类
     * @return 不可变字段列表（保持父类到子类的声明顺序）
     */
    public static List<Field> persistentFields(Class<?> type) {
        if (type == null) {
            return Collections.emptyList();
        }
        List<Field> cached = PERSISTENT_FIELDS.get(type);
        if (cached != null) {
            return cached;
        }
        List<Field> fields = new ArrayList<>();
        for (Field field : ReflectUtils.getPersistentFields(type)) {
            if (!isIgnored(field)) {
                fields.add(field);
            }
        }
        List<Field> result = List.copyOf(fields);
        PERSISTENT_FIELDS.put(type, result);
        return result;
    }

    /**
     * 字段是否被注解显式排除（不参与读写映射）。
     *
     * @param field 字段
     * @return true 表示忽略
     */
    public static boolean isIgnored(Field field) {
        if (field == null) {
            return true;
        }
        if (field.isAnnotationPresent(ColumnIgnore.class)) {
            return true;
        }
        Annotation tableField = annotationOf(field, MP_TABLE_FIELD, MP_TABLE_FIELD_CLASS);
        if (tableField != null) {
            try {
                Object exist = ReflectUtils.invoke(tableField, "exist", Object.class);
                if (exist instanceof Boolean b && !b) {
                    return true;
                }
            } catch (Throwable ignored) {
                // 成员类型缺失（只带注解 jar、不带 mybatis）时按「未排除」处理
            }
        }
        return false;
    }

    // ==================== 表名 ====================

    /**
     * 取实体注解声明的表名：MyBatis-Plus {@code @TableName} 优先，其次 utils {@code @TableName}。
     *
     * @param entityClass 实体类
     * @return 注解表名；未标注返回 null（由调用方回落到驼峰转下划线）
     */
    public static String annotatedTableName(Class<?> entityClass) {
        if (entityClass == null) {
            return null;
        }
        Object cached = TABLE_NAMES.get(entityClass);
        if (cached != null) {
            return cached == MISSING ? null : (String) cached;
        }
        String name = null;
        Annotation mp = annotationOf(entityClass, MP_TABLE_NAME, MP_TABLE_NAME_CLASS);
        if (mp != null) {
            Object value = ReflectUtils.invoke(mp, "value", Object.class);
            if (value instanceof String text && !text.isBlank()) {
                name = text.trim();
            }
        }
        if (name == null) {
            TableName annotation = entityClass.getAnnotation(TableName.class);
            if (annotation != null && !annotation.value().isEmpty()) {
                name = annotation.value();
            }
        }
        TABLE_NAMES.put(entityClass, name == null ? MISSING : name);
        return name;
    }

    // ==================== 内部解析 ====================

    /**
     * 按「注解列名 → 原样 → 小写 → 驼峰 → 宽松」顺序解析字段（仅缓存未命中时调用）。
     */
    private static Field resolveField(Class<?> entityClass, String columnName) {
        Field annotated = annotatedField(entityClass, columnName);
        if (annotated != null) {
            return annotated;
        }
        String[] candidates = {
                columnName,
                columnName.toLowerCase(),
                toCamelCase(columnName)
        };
        Class<?> current = entityClass;
        while (current != null && current != Object.class) {
            for (String candidate : candidates) {
                Field field = ReflectUtils.findField(current, candidate);
                if (field != null && !isIgnored(field)) {
                    return field;
                }
            }
            // 兜底：忽略大小写与下划线的宽松匹配，覆盖 H2/Oracle 大写蛇形标签
            // （如 DEPT_ID → 字段 deptId、TOTAL_SALARY → totalSalary）
            Field loose = findFieldLoose(current, columnName);
            if (loose != null) {
                return loose;
            }
            current = current.getSuperclass();
        }
        return null;
    }

    /**
     * 注解声明的列名索引查找（列名大小写不敏感）。
     */
    private static Field annotatedField(Class<?> entityClass, String columnName) {
        Map<String, Field> index = ANNOTATED_COLUMNS.computeIfAbsent(entityClass, EntityFieldMapper::buildAnnotationIndex);
        if (index.isEmpty()) {
            return null;
        }
        Field field = index.get(columnName.toLowerCase());
        if (field == null) {
            // 列名带大小写/下划线差异时再用宽松键兜底（注解列名精确匹配是主路径）
            field = index.get(columnName.replace("_", "").toLowerCase());
        }
        return field;
    }

    /**
     * 构建「注解列名（小写，含去下划线键）→ 字段」索引。
     */
    private static Map<String, Field> buildAnnotationIndex(Class<?> entityClass) {
        Map<String, Field> index = new LinkedHashMap<>();
        Class<?> current = entityClass;
        while (current != null && current != Object.class) {
            for (Field field : ReflectUtils.getPersistentFields(current)) {
                String column = annotatedColumnOf(field);
                if (column == null) {
                    continue;
                }
                index.putIfAbsent(column.toLowerCase(), field);
                index.putIfAbsent(column.replace("_", "").toLowerCase(), field);
            }
            current = current.getSuperclass();
        }
        return index;
    }

    /**
     * 取字段注解声明的列名（未声明返回 null）。
     *
     * <p>MyBatis-Plus {@code @TableField.value} 优先（普通列），其次 {@code @TableId.value}（主键列）；
     * 注解值为空串时视为「未声明列名」，回落到字段名。</p>
     */
    private static String annotatedColumnOf(Field field) {
        if (field == null) {
            return null;
        }
        String column = annotationText(annotationOf(field, MP_TABLE_FIELD, MP_TABLE_FIELD_CLASS), "value");
        if (column == null) {
            column = annotationText(annotationOf(field, MP_TABLE_ID, MP_TABLE_ID_CLASS), "value");
        }
        return column;
    }

    /**
     * 读注解的字符串属性，空白视为未声明。
     */
    private static String annotationText(Annotation annotation, String method) {
        if (annotation == null) {
            return null;
        }
        try {
            Object value = ReflectUtils.invoke(annotation, method, Object.class);
            if (value instanceof String text && !text.isBlank()) {
                return text.trim();
            }
        } catch (Throwable ignored) {
            // 成员类型缺失或代理不可调用：按未声明处理
        }
        return null;
    }

    /**
     * 读取元素上的可选注解；注解类不在 classpath 时返回 null（MyBatis-Plus 是可选依赖）。
     *
     * <p><b>必须吞 {@link Throwable}</b>：注解的成员类型可能不在 classpath（例如
     * {@code @TableField} 的 {@code jdbcType()} 指向 {@code org.apache.ibatis.type.JdbcType}，
     * 只带注解 jar、不带 mybatis 时会抛 {@code NoClassDefFoundError}）。这种情况下按「没有该注解」
     * 处理，让名称匹配继续工作，不能把整个查询打崩。</p>
     */
    private static Annotation annotationOf(java.lang.reflect.AnnotatedElement element,
                                          String fqn,
                                          java.util.function.Supplier<Class<? extends Annotation>> loader) {
        Class<? extends Annotation> type = loader.get();
        if (type == null) {
            return null;
        }
        try {
            return element.getAnnotation(type);
        } catch (Throwable ignored) {
            // 注解成员类型缺失（可选依赖不完整）：当作未标注
            return null;
        }
    }

    /**
     * 按忽略大小写与下划线的规则宽松查找字段。
     */
    private static Field findFieldLoose(Class<?> type, String columnName) {
        String normalizedColumn = columnName.replace("_", "").toLowerCase();
        for (Field field : ReflectUtils.getPersistentFields(type)) {
            if (isIgnored(field)) {
                continue;
            }
            String normalizedField = field.getName().replace("_", "").toLowerCase();
            if (normalizedField.equals(normalizedColumn)) {
                return field;
            }
        }
        return null;
    }

    /**
     * 下划线列名转驼峰属性名（如 {@code user_name} → {@code userName}）。
     *
     * @param name 原始列名
     * @return 驼峰属性名
     */
    public static String toCamelCase(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        boolean upperNext = false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '_') {
                upperNext = true;
            } else if (upperNext) {
                sb.append(Character.toUpperCase(ch));
                upperNext = false;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    // ==================== MyBatis-Plus 注解类懒加载 ====================

    /** 表名注解类（懒加载，失败占位）。 */
    private static final java.util.function.Supplier<Class<? extends Annotation>> MP_TABLE_NAME_CLASS =
            () -> loadAnnotation(MP_TABLE_NAME, mpTableNameClass, c -> mpTableNameClass = c);

    /** 主键注解类（懒加载，失败占位）。 */
    private static final java.util.function.Supplier<Class<? extends Annotation>> MP_TABLE_ID_CLASS =
            () -> loadAnnotation(MP_TABLE_ID, mpTableIdClass, c -> mpTableIdClass = c);

    /** 字段注解类（懒加载，失败占位）。 */
    private static final java.util.function.Supplier<Class<? extends Annotation>> MP_TABLE_FIELD_CLASS =
            () -> loadAnnotation(MP_TABLE_FIELD, mpTableFieldClass, c -> mpTableFieldClass = c);

    /**
     * 懒加载注解类：成功返回注解类，失败返回 null 并用 {@code Void.class} 占位避免重复探测。
     */
    @SuppressWarnings("unchecked")
    private static Class<? extends Annotation> loadAnnotation(String fqn,
                                                              Class<? extends Annotation> cached,
                                                              java.util.function.Consumer<Class<? extends Annotation>> setter) {
        if (cached != null) {
            return cached == sentinel() ? null : cached;
        }
        Class<? extends Annotation> loaded = null;
        try {
            Class<?> type = ReflectUtils.loadClass(fqn, false, EntityFieldMapper.class.getClassLoader());
            if (Annotation.class.isAssignableFrom(type)) {
                loaded = (Class<? extends Annotation>) type;
            }
        } catch (Throwable ignored) {
            // 可选依赖缺失：整条注解规则跳过，不影响名称匹配
        }
        setter.accept(loaded == null ? sentinel() : loaded);
        return loaded;
    }

    /**
     * 未探测成功的占位类型。
     *
     * <p>{@code Void} 是 final 且不是注解类型，{@code Class<Void>} 不能直接转
     * {@code Class<? extends Annotation>}（javac 报 inconvertible types）；
     * 必须先过一层 raw {@code Class}，这是「用非注解类表示缺失」的唯一合法写法。</p>
     *
     * @return 占位类型（恒为 {@code Void.class}）
     */
    @SuppressWarnings("unchecked")
    private static Class<? extends Annotation> sentinel() {
        return (Class<? extends Annotation>) (Class<?>) Void.class;
    }
}
