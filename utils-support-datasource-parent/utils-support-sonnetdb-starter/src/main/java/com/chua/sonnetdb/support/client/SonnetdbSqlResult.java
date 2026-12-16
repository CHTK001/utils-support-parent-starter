package com.chua.sonnetdb.support.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SonnetDB 一次 SQL 执行的结果。
 *
 * <p>对应服务端 {@code application/x-ndjson} 流的三段结构：{@code meta}（列元信息）、
 * 若干行（JSON 数组）、{@code end}（行数 / 影响行数 / 截断标记）。非 SELECT 语句没有列与行，
 * 只有 {@link #recordsAffected()}。</p>
 *
 * @param columns         列名；非 SELECT 语句为空列表
 * @param rows            数据行，每行与 {@link #columns()} 等长、允许 null 元素
 * @param recordsAffected 影响行数；服务端未给出时为 -1
 * @param rowCount        服务端统计的返回行数；未给出时为 -1
 * @param truncated       服务端是否因预算截断结果
 * @author CH
 * @since 4.0.0.51
 */
public record SonnetdbSqlResult(
        List<String> columns,
        List<List<Object>> rows,
        int recordsAffected,
        long rowCount,
        boolean truncated
) {

    /**
     * 规范构造器：集合做防御性拷贝，允许行内元素为 null。
     *
     * @param columns         列名
     * @param rows            数据行
     * @param recordsAffected 影响行数
     * @param rowCount        返回行数
     * @param truncated       是否截断
     */
    public SonnetdbSqlResult {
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
     * 把结果转成「列名 → 值」的行列表（保留 null 值）。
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
