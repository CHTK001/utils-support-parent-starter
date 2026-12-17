package com.chua.travel.model;

/**
 * 物理分片盘点（诊断用）。
 *
 * @param shard   分片名（逻辑表 + 后缀）
 * @param count   行数
 * @param earliest 最早落库时间（毫秒，0 表示空片）
 * @param latest  最晚落库时间（毫秒，0 表示空片）
 * @author CH
 * @since 4.0.0.53
 */
public record TimeRawStat(String shard, long count, long earliest, long latest) {

    /**
     * 是否空分片。
     *
     * @return 无行返回 true
     */
    public boolean empty() {
        return count <= 0;
    }
}
