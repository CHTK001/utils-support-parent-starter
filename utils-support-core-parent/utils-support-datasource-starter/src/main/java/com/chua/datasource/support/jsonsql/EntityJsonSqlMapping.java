package com.chua.datasource.support.jsonsql;

import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.datasource.support.engine.EntityFieldMapper;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 基于实体注解的 {@link JsonSqlMapping} 默认实现。
 *
 * <p>表名解析唯一委托 {@link AbstractEngine#resolveTableName(Class)}，
 * 列名与忽略字段唯一委托 {@link EntityFieldMapper}（与 JdbcEngine / JdbcReactorEngine
 * 完全同一套规则）：MyBatis-Plus {@code @TableName}/{@code @TableId}/{@code @TableField}
 * 优先，utils {@code @TableName}/{@code @ColumnIgnore} 次之，未标注回落驼峰转下划线。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
@Spi("entity")
public final class EntityJsonSqlMapping implements JsonSqlMapping {

    private final Map<String, Entry> tables = new LinkedHashMap<>();
    private final Map<String, Map<String, Entry>> fields = new LinkedHashMap<>();

    /**
     * 创建空映射，按 {@link #register(Class...)} 注册实体。
     */
    public EntityJsonSqlMapping() {
    }

    /**
     * 通过 SPI 取默认实现并注册实体。
     *
     * @param entityClasses 实体类
     * @return 映射
     */
    public static JsonSqlMapping of(Class<?>... entityClasses) {
        JsonSqlMapping mapping = ServiceProvider.of(JsonSqlMapping.class).getExtension("entity");
        EntityJsonSqlMapping entityMapping = mapping instanceof EntityJsonSqlMapping impl
                ? impl : new EntityJsonSqlMapping();
        return entityMapping.register(entityClasses);
    }

    @Override
    public synchronized EntityJsonSqlMapping register(Class<?>... entityClasses) {
        if (entityClasses == null) {
            return this;
        }
        for (Class<?> entityClass : entityClasses) {
            if (entityClass == null) {
                continue;
            }
            String logical = entityClass.getSimpleName();
            String physical = AbstractEngine.resolveTableName(entityClass);
            SqlName.checkSimple(physical, "物理表名");
            tables.put(logical.toLowerCase(Locale.ROOT),
                    new Entry(logical, physical, null, false, true, true, true));
            Map<String, Entry> columnMap = new LinkedHashMap<>();
            for (Field field : EntityFieldMapper.persistentFields(entityClass)) {
                String column = EntityFieldMapper.columnOf(field);
                SqlName.checkSimple(column, "物理列名");
                String name = field.getName();
                String type = typeOf(field.getType());
                columnMap.put(name.toLowerCase(Locale.ROOT),
                        new Entry(name, column, type, isPrimaryKey(field), true, true, true));
            }
            fields.put(logical.toLowerCase(Locale.ROOT), columnMap);
        }
        return this;
    }

    @Override
    public Entry table(String logicalTable) {
        return logicalTable == null ? null : tables.get(logicalTable.toLowerCase(Locale.ROOT));
    }

    @Override
    public Entry field(String logicalTable, String logicalField) {
        if (logicalTable == null || logicalField == null) {
            return null;
        }
        Map<String, Entry> columns = fields.get(logicalTable.toLowerCase(Locale.ROOT));
        return columns == null ? null : columns.get(logicalField.toLowerCase(Locale.ROOT));
    }

    @Override
    public Set<String> allowedOperations(String logicalTable) {
        return null;
    }

    @Override
    public List<String> tables() {
        return Collections.unmodifiableList(new LinkedHashSet<>(tables.values()).stream()
                .map(Entry::logical).toList());
    }

    /**
     * 判断字段是否为主键（MyBatis-Plus {@code @TableId} 或 utils {@code @TableId}）。
     *
     * @param field 字段
     * @return 主键返回 true
     */
    private static boolean isPrimaryKey(Field field) {
        if (field == null) {
            return false;
        }
        for (java.lang.annotation.Annotation annotation : field.getAnnotations()) {
            String name = annotation.annotationType().getName();
            if ("com.baomidou.mybatisplus.annotation.TableId".equals(name)
                    || "com.chua.datasource.support.annotation.TableId".equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 推断字段的简单类型名。
     *
     * @param type Java 类型
     * @return 类型名
     */
    static String typeOf(Class<?> type) {
        if (type == null) {
            return "string";
        }
        if (Number.class.isAssignableFrom(type)
                || type.isPrimitive() && type != boolean.class && type != char.class) {
            return "number";
        }
        if (type == boolean.class || Boolean.class == type) {
            return "boolean";
        }
        String name = type.getName().toLowerCase(Locale.ROOT);
        if (name.contains("date") || name.contains("time")) {
            return "date";
        }
        if (name.contains("map") || name.contains("json")) {
            return "json";
        }
        return "string";
    }
}
