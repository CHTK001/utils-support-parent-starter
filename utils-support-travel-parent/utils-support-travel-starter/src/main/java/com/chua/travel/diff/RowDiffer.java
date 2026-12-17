package com.chua.travel.diff;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 行比对：逐列差异、主键指纹与整行指纹。
 *
 * <p>多字段修改、单字段修改、删除都能落到同一套输出：UPDATE 用
 * {@link #diff(Map, Map)} 得到多列差异；DELETE 没有 after，消费方按
 * {@code before} 整行处理；主键变更由调用方拆成 DELETE + INSERT 两条，
 * 指纹变化本身可作为判据。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class RowDiffer {

    private RowDiffer() {
    }

    /**
     * 逐列比较（列名按字典序，集合稳定）。
     *
     * @param before 修改前行（可空，空表示全列新增）
     * @param after  修改后行（可空，空表示整行删除）
     * @return 差异列表；完全相同返回空列表
     */
    public static List<FieldChange> diff(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> left = before == null ? Map.of() : before;
        Map<String, Object> right = after == null ? Map.of() : after;
        Set<String> columns = new TreeSet<>(left.keySet());
        columns.addAll(right.keySet());
        List<FieldChange> changes = new ArrayList<>();
        for (String column : columns) {
            Object oldValue = left.get(column);
            Object newValue = right.get(column);
            if (!Objects.equals(oldValue, newValue)) {
                changes.add(new FieldChange(column, oldValue, newValue));
            }
        }
        return List.copyOf(changes);
    }

    /**
     * 逐列差异转成「列名 → 差异」映射，便于整体存 JSON 与页面渲染。
     *
     * @param before 修改前行
     * @param after  修改后行
     * @return 有序映射；无变化返回空 map
     */
    public static Map<String, Object> changedMap(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (FieldChange change : diff(before, after)) {
            out.put(change.column(), change);
        }
        return out;
    }

    /**
     * 主键指纹：按给定主键列拼接取值后取 MD5；无主键列时退化为整行指纹。
     *
     * @param row        行（可空，null 返回空串）
     * @param pkColumns  主键列（可空，空时用整行）
     * @return 32 位小写十六进制指纹
     */
    public static String pkHash(Map<String, Object> row, Set<String> pkColumns) {
        if (row == null || row.isEmpty()) {
            return "";
        }
        StringBuilder source = new StringBuilder();
        if (pkColumns == null || pkColumns.isEmpty()) {
            for (String column : new TreeSet<>(row.keySet())) {
                source.append(column).append('=').append(row.get(column)).append(';');
            }
        } else {
            for (String column : new TreeSet<>(pkColumns)) {
                source.append(column).append('=').append(row.get(column)).append(';');
            }
        }
        return md5(source.toString());
    }

    /**
     * 计算 MD5 十六进制串。
     *
     * @param text 原文
     * @return 32 位小写十六进制；算法不可用时返回空串（不抛异常打断采集）
     */
    static String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                out.append(Character.forDigit((b >> 4) & 0xF, 16));
                out.append(Character.forDigit(b & 0xF, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }
}
