package com.chua.common.support.datasource.join;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;

import java.util.*;

/**
 * 内连接策略。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi(value = "inner", order = 100)
public class InnerJoinStrategy implements JoinStrategy {

    @Override
    public String name() {
        return "inner";
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public List<Map<String, Object>> execute(JoinContext ctx) {
        // JoinContext 契约：行集合为 null 按空集合处理（构造器保留 null 语义、实现侧归一，
        // 与 projectColumns 允许 null 的口径一致；先判空再分组/迭代，避免 NPE 把合法空查询打成异常）
        List<Map<String, Object>> leftRows = ctx.leftRows() == null ? Collections.emptyList() : ctx.leftRows();
        List<Map<String, Object>> rightRows = ctx.rightRows() == null ? Collections.emptyList() : ctx.rightRows();
        Map<String, List<Map<String, Object>>> rightGrouped = groupBy(rightRows, ctx.rightKey());
        List<Map<String, Object>> result = Wraps.list();
        for (Map<String, Object> left : leftRows) {
            String leftVal = String.valueOf(left.get(ctx.leftKey()));
            List<Map<String, Object>> matchingRight = rightGrouped.getOrDefault(leftVal, Collections.emptyList());
            for (Map<String, Object> right : matchingRight) {
                Map<String, Object> merged = Wraps.linkedMap();
                merged.putAll(left);
                merged.putAll(right);
                if (ctx.projectColumns() != null && !ctx.projectColumns().isEmpty()) {
                    Map<String, Object> projected = Wraps.linkedMap();
                    for (String col : ctx.projectColumns()) {
                        if (merged.containsKey(col)) {
                            projected.put(col, merged.get(col));
                        }
                    }
                    result.add(projected);
                } else {
                    result.add(merged);
                }
            }
        }
        return result;
    }

    private static Map<String, List<Map<String, Object>>> groupBy(
            List<Map<String, Object>> rows, String key) {
        Map<String, List<Map<String, Object>>> map = Wraps.map();
        for (Map<String, Object> row : rows) {
            String val = String.valueOf(row.get(key));
            map.computeIfAbsent(val, k -> Wraps.list()).add(row);
        }
        return map;
    }
}
