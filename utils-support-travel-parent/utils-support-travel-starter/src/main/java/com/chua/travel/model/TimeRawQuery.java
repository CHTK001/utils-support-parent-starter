package com.chua.travel.model;

/**
 * 查询条件：库/表/主键/操作/traceId/字段名 + 三类时间窗 + 位点窗 + 分页。
 *
 * <p>条件之间为 AND；同一字段内为空表示不限。位点窗走 {@code seq} 闭开，
 * 时间窗按 {@link #ingest()} 分片收窄（回溯轴默认落库时间），
 * {@link #event()} 与 {@link #save()} 在内存侧二次过滤。</p>
 *
 * @param kind     记录类型（可空）
 * @param sourceId 来源标识（可空）
 * @param database 库名（可空）
 * @param table    表名（可空）
 * @param op       操作类型（可空）
 * @param pkHash   主键指纹（可空）
 * @param traceId  链路标识（可空）
 * @param field    出现过变更的列名（可空）
 * @param keyword  载荷关键字（可空，大小写不敏感的子串匹配）
 * @param seqFrom  位点起点（含，null 不限）
 * @param seqTo    位点终点（不含，null 不限）
 * @param event    源端发生时间窗（不可为 null）
 * @param ingest   落库时间窗（不可为 null，用于分片收窄）
 * @param save     业务写入时间窗（不可为 null）
 * @param pageNum  页码（从 1 起，非正按 1）
 * @param pageSize 每页条数（非正按 20）
 * @author CH
 * @since 4.0.0.53
 */
public record TimeRawQuery(String kind, String sourceId, String database, String table, String op,
                           String pkHash, String traceId, String field, String keyword,
                           Long seqFrom, Long seqTo, TimeRawWindow event, TimeRawWindow ingest,
                           TimeRawWindow save, int pageNum, int pageSize) {

    /**
     * 紧凑构造器：补默认值并按需冻结窗口。
     */
    public TimeRawQuery {
        kind = blankToNull(kind);
        sourceId = blankToNull(sourceId);
        database = blankToNull(database);
        table = blankToNull(table);
        op = blankToNull(op);
        pkHash = blankToNull(pkHash);
        traceId = blankToNull(traceId);
        field = blankToNull(field);
        keyword = blankToNull(keyword);
        event = event == null ? TimeRawWindow.all() : event;
        ingest = ingest == null ? TimeRawWindow.all() : ingest;
        save = save == null ? TimeRawWindow.all() : save;
        pageNum = pageNum <= 0 ? 1 : pageNum;
        pageSize = pageSize <= 0 ? 20 : pageSize;
    }

    /**
     * 全量查询（第 1 页 20 条）。
     *
     * @return 条件
     */
    public static TimeRawQuery all() {
        return new TimeRawQuery(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, 1, 20);
    }

    /**
     * 按表查询（第 1 页）。
     *
     * @param database 库名
     * @param table    表名
     * @return 条件
     */
    public static TimeRawQuery ofTable(String database, String table) {
        return new TimeRawQuery(null, null, database, table, null, null, null, null, null,
                null, null, null, null, null, 1, 20);
    }

    /**
     * 按主键指纹查询（行版本链）。
     *
     * @param database 库名
     * @param table    表名
     * @param pkHash   主键指纹
     * @return 条件
     */
    public static TimeRawQuery ofRow(String database, String table, String pkHash) {
        return new TimeRawQuery(null, null, database, table, null, pkHash, null, null, null,
                null, null, null, null, null, 1, 1000);
    }

    /**
     * 空串归一为 null。
     *
     * @param value 原始值
     * @return null 或去空白后的值
     */
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 偏移量。
     *
     * @return 偏移
     */
    public long offset() {
        return (long) (pageNum - 1) * pageSize;
    }
}
