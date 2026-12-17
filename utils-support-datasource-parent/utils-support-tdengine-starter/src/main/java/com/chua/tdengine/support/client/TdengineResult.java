package com.chua.tdengine.support.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TDengine REST 一次执行的结果。
 *
 * @param columns       列名（来自 {@code column_meta} 或 2.x 的 {@code head}）
 * @param rows          数据行（每行与列等长，允许 null 元素）
 * @param rowsAffected  写入影响行数；查询与 DDL 为 0
 * @author CH
 * @since 4.0.0.51
 */
public record TdengineResult(List<String> columns, List<List<Object>> rows, int rowsAffected) {

    /**
     * 规范构造器：集合做防御性拷贝。
     *
     * @param columns      列名
     * @param rows         数据行
     * @param rowsAffected 影响行数
     */
    public TdengineResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
        List<List<Object>> copied = new ArrayList<>(rows == null ? 0 : rows.size());
        if (rows != null) {
            for (List<Object> row : rows) {
                copied.add(row == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(row)));
            }
        }
        rows = Collections.unmodifiableList(copied);
    }

    /**
     * 是否有返回行。
     *
     * @return 有行返回 true
     */
    public boolean hasRows() {
        return !rows.isEmpty();
    }

    /**
     * 转「列名 → 值」行列表（保留 null 值）。
     *
     * @return 行映射列表
     */
    public List<Map<String, Object>> asMaps() {
        List<Map<String, Object>> maps = new ArrayList<>(rows.size());
        for (List<Object> row : rows) {
            Map<String, Object> map = new LinkedHashMap<>(columns.size() * 2);
            for (int i = 0; i < columns.size(); i++) {
                map.put(columns.get(i), i < row.size() ? row.get(i) : null);
            }
            maps.add(map);
        }
        return maps;
    }
}
