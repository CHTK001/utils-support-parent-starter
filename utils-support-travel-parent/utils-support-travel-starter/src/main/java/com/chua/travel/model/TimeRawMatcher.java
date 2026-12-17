package com.chua.travel.model;

import java.util.Locale;

/**
 * 记录与查询条件的匹配判定（各存储实现共用的唯一一份）。
 *
 * <p>存储只需按位点/时间窗收窄候选集，其余条件（库表/操作/主键/字段/关键字）
 * 一律走这里，避免内存、JDBC、Redis 三份实现各写一套判定而语义漂移。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class TimeRawMatcher {

    private TimeRawMatcher() {
    }

    /**
     * 判断记录是否命中查询条件（不含过期判定，过期由调用方跳过）。
     *
     * @param record 记录
     * @param query  条件
     * @return 命中返回 true
     */
    public static boolean matches(TimeRawRecord record, TimeRawQuery query) {
        if (query.kind() != null && !query.kind().equals(record.kind())) {
            return false;
        }
        if (query.sourceId() != null && !query.sourceId().equals(record.sourceId())) {
            return false;
        }
        if (query.database() != null && !query.database().equals(record.database())) {
            return false;
        }
        if (query.table() != null && !query.table().equals(record.table())) {
            return false;
        }
        if (query.op() != null && !query.op().equalsIgnoreCase(record.op())) {
            return false;
        }
        if (query.pkHash() != null && !query.pkHash().equals(record.pkHash())) {
            return false;
        }
        if (query.traceId() != null && !query.traceId().equals(record.traceId())) {
            return false;
        }
        if (query.field() != null && !record.changed().containsKey(query.field())) {
            return false;
        }
        if (query.seqFrom() != null && record.seq() < query.seqFrom()) {
            return false;
        }
        if (query.seqTo() != null && record.seq() >= query.seqTo()) {
            return false;
        }
        if (!query.ingest().contains(record.ingestTime())) {
            return false;
        }
        if (!query.event().contains(record.eventTime())) {
            return false;
        }
        if (!query.save().unlimited() && (record.saveTime() <= 0 || !query.save().contains(record.saveTime()))) {
            return false;
        }
        if (query.keyword() != null) {
            String haystack = record.payload() + '|' + record.before() + '|' + record.after() + '|' + record.changed();
            if (!haystack.toLowerCase(Locale.ROOT).contains(query.keyword().toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }
}
