package com.chua.datalake.support.cdc.capture;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条变更事件（被动采集器的标准输出）。
 *
 * <p>与各数据库的原始日志格式解耦：行像已经按源表列名解析成 {@code Map<列名, 值>}，
 * 消费方（同步任务）不必再关心 mysql-binlog 的 {@code Serializable[]}、
 * PostgreSQL 的 {@code tuple} 之类的差异。{@code before}/{@code after} 只在对应操作上有值：</p>
 * <ul>
 *   <li>{@link #OP_INSERT}：{@code after} 有值</li>
 *   <li>{@link #OP_UPDATE}：{@code before} 与 {@code after} 都有值（主键变更时两者主键可能不同）</li>
 *   <li>{@link #OP_DELETE}：{@code before} 有值</li>
 * </ul>
 *
 * @param op       操作类型：{@link #OP_INSERT} / {@link #OP_UPDATE} / {@link #OP_DELETE}
 * @param database 来源库名，可为 null
 * @param table    来源表名，可为 null
 * @param before   变更前整行（列名 → 值），无则为 null
 * @param after    变更后整行（列名 → 值），无则为 null
 * @author CH
 * @since 4.0.0.51
 */
public record CdcChangeEvent(String op, String database, String table,
                             Map<String, Object> before, Map<String, Object> after) {

    /**
     * 插入。
     */
    public static final String OP_INSERT = "INSERT";

    /**
     * 更新。
     */
    public static final String OP_UPDATE = "UPDATE";

    /**
     * 删除。
     */
    public static final String OP_DELETE = "DELETE";

    /**
     * 紧凑构造器：行像做防御性拷贝，避免实现方复用同一个可变 Map 导致串行错乱。
     *
     * <p>不能用 {@code Map.copyOf}：行像里列值可以为 null（该列就是 NULL），
     * 而 {@code Map.copyOf} 遇 null 值直接 NPE。</p>
     */
    public CdcChangeEvent {
        before = immutable(before);
        after = immutable(after);
    }

    /**
     * 只读拷贝，允许 null 值。
     *
     * @param source 原始行像，可为 null
     * @return 只读行像；入参为 null 时返回 null
     */
    private static Map<String, Object> immutable(Map<String, Object> source) {
        return source == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
