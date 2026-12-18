package com.chua.travel.rollback;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一条反做操作（回滚预览用，不落库、不执行）。
 *
 * @param seq      原记录位点（按它倒序生成）
 * @param op       反做操作类型（INSERT / UPDATE / DELETE）
 * @param database 库名（可空）
 * @param table    表名
 * @param before   反做前像（执行前的当前值）
 * @param after    反做后像（执行后应恢复的值）
 * @param sql      可执行 SQL（标识符已校验，值一律用 {@code ?} 占位；非法表/列时为 null）
 * @param params   SQL 参数
 * @author CH
 * @since 4.0.0.53
 */
public record RollbackOperation(long seq, String op, String database, String table,
                                Map<String, Object> before, Map<String, Object> after,
                                String sql, List<Object> params) {

    /**
     * 紧凑构造器：行像与参数不可变。
     */
    public RollbackOperation {
        before = copy(before);
        after = copy(after);
        params = params == null ? List.of() : List.copyOf(params);
    }

    /**
     * 可读副本（保留 null 值）。
     *
     * @param source 源行
     * @return 不可变副本
     */
    private static Map<String, Object> copy(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * 是否生成了可执行 SQL。
     *
     * @return 有 SQL 返回 true
     */
    public boolean executable() {
        return sql != null && !sql.isBlank();
    }
}
