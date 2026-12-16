package com.chua.datalake.support.model;

import java.time.LocalDateTime;

/**
 * 单张物理分片表的可观测统计（只读盘点，不建表不删表）。
 *
 * <p>由门户按已存在物理表逐表 `COUNT(*)` 与 `MIN/MAX(ingest_time)` 汇总；
 * 空表行数为 0、首尾时刻为 null。清理过期分片属保留策略，不在本模型内执行。</p>
 *
 * @param tableName    物理表名
 * @param rowCount     行数
 * @param earliest     最早受理时刻（空表为 null）
 * @param latest       最晚受理时刻（空表为 null）
 *
 * @author CH
 * @since 4.0.0.52
 */
public record DeltaShardStat(String tableName, long rowCount, LocalDateTime earliest, LocalDateTime latest) {
}
