package com.chua.travel.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条原始记录（数据库行变更、数据湖事件或其它需要按时间回溯的原始载荷）。
 *
 * <p><b>三类记录共用一个形状</b>：{@link #kind()} 区分来源
 * （{@code db-change} / {@code datalake-event} / 自定义），其余字段按需填充。
 * 数据库变更用 {@code database/table/op/before/after/changed}，
 * 数据湖事件用 {@code payload} 与 {@code tags}（pipelineId/serviceId/topics）。
 * 历史日志的职责是留痕回放，不展开业务列。</p>
 *
 * <p>时间语义三选一不可混：{@link #eventTime()} 源端发生时间（binlog 提交时间）、
 * {@link #ingestTime()} 捕获落库时间（默认回溯轴与分片键）、
 * {@link #saveTime()} 业务写入时间（可为 0，缺失不伪造）。</p>
 *
 * @param seq       全局序号（由存储分配，未落盘为 0）
 * @param kind      记录类型（{@code db-change} / {@code datalake-event} / 自定义）
 * @param sourceId  来源标识（数据源 ID / 管线服务 ID 等）
 * @param database  来源库名（可空）
 * @param table     来源表名（可空）
 * @param op        操作类型（INSERT / UPDATE / DELETE，可空）
 * @param pkHash    主键指纹（无主键表用全列指纹，可空）
 * @param before    变更前整行（不可变副本，可空）
 * @param after     变更后整行（不可变副本，可空）
 * @param changed   逐列差异（列名 → 字段差异，不可变副本，可空）
 * @param payload   原始载荷 JSON（数据湖事件正文等，可空）
 * @param eventTime 源端发生时间（毫秒）
 * @param ingestTime 捕获落库时间（毫秒）
 * @param saveTime  业务写入时间（毫秒，0 表示未知）
 * @param expireAt  过期时刻（毫秒，0 表示不过期）
 * @param actor     操作人（可空；底层不做治理，仅留痕）
 * @param traceId   链路标识（可空）
 * @param position  捕获位点（binlog 位点 / LSN，可空）
 * @param tags      附加标签（不可变副本，可空）
 * @author CH
 * @since 4.0.0.53
 */
public record TimeRawRecord(long seq, String kind, String sourceId, String database, String table,
                            String op, String pkHash, Map<String, Object> before, Map<String, Object> after,
                            Map<String, Object> changed, String payload, long eventTime, long ingestTime,
                            long saveTime, long expireAt, String actor, String traceId, String position,
                            Map<String, String> tags) {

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
     * 紧凑构造器：行像与标签做不可变拷贝（允许 null 值，不能用 {@link Map#copyOf}）。
     */
    public TimeRawRecord {
        before = immutable(before);
        after = immutable(after);
        changed = immutable(changed);
        tags = immutableTags(tags);
        kind = kind == null || kind.isBlank() ? "raw" : kind;
        sourceId = sourceId == null ? "" : sourceId;
        database = database == null ? "" : database;
        table = table == null ? "" : table;
        op = op == null ? "" : op;
        pkHash = pkHash == null ? "" : pkHash;
        payload = payload == null ? "" : payload;
        actor = actor == null ? "" : actor;
        traceId = traceId == null ? "" : traceId;
        position = position == null ? "" : position;
        if (ingestTime <= 0) {
            ingestTime = System.currentTimeMillis();
        }
        if (eventTime <= 0) {
            eventTime = ingestTime;
        }
    }

    /**
     * 行像不可变副本（保留 null 值）。
     *
     * @param source 源行
     * @return 不可变副本；null 返回空 map
     */
    private static Map<String, Object> immutable(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * 标签不可变副本。
     *
     * @param source 源标签
     * @return 不可变副本；null 返回空 map
     */
    private static Map<String, String> immutableTags(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * 回填序号（存储分配 seq 后返回副本，不修改原对象）。
     *
     * @param newSeq 新序号
     * @return 带序号的新记录
     */
    public TimeRawRecord withSeq(long newSeq) {
        return new TimeRawRecord(newSeq, kind, sourceId, database, table, op, pkHash,
                before, after, changed, payload, eventTime, ingestTime, saveTime,
                expireAt, actor, traceId, position, tags);
    }

    /**
     * 是否插入。
     *
     * @return 插入返回 true
     */
    public boolean isInsert() {
        return OP_INSERT.equalsIgnoreCase(op);
    }

    /**
     * 是否更新。
     *
     * @return 更新返回 true
     */
    public boolean isUpdate() {
        return OP_UPDATE.equalsIgnoreCase(op);
    }

    /**
     * 是否删除。
     *
     * @return 删除返回 true
     */
    public boolean isDelete() {
        return OP_DELETE.equalsIgnoreCase(op);
    }

    /**
     * 是否已过期。
     *
     * @param now 当前时刻（毫秒）
     * @return 设置了过期时刻且已到点返回 true
     */
    public boolean expired(long now) {
        return expireAt > 0 && expireAt <= now;
    }
}
