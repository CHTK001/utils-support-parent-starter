package com.chua.travel.diff;

/**
 * 单列差异（「修改前 → 修改后」）。
 *
 * @param column 列名
 * @param before 修改前值（可空）
 * @param after  修改后值（可空）
 * @author CH
 * @since 4.0.0.53
 */
public record FieldChange(String column, Object before, Object after) {

    /**
     * 是否真的变化（两边都为 null 视为未变化）。
     *
     * @return 变化返回 true
     */
    public boolean changed() {
        return before != null || after != null;
    }
}
