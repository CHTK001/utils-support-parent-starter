package com.chua.common.support.lang.datasource.transfer;

/**
 * 转换器能力声明：哪些语句类型、哪些子句能被真实表达。
 *
 * <p>能力位只回答「该目标语言有没有对应的语义」，不代表已在真实服务上验证过；
 * 真实服务验证结论写在模块文档与验收报告里。凡能力位为 false 的语句，转换器必须
 * 抛 {@link UnsupportedOperationException} 并写明原因，禁止静默丢弃子句。</p>
 *
 * @param select    是否支持 SELECT
 * @param insert    是否支持 INSERT
 * @param update    是否支持 UPDATE
 * @param delete    是否支持 DELETE
 * @param predicate 是否支持 WHERE 条件
 * @param sort      是否支持 ORDER BY
 * @param paging    是否支持 LIMIT/OFFSET
 * @param note      能力说明（不支持项的原因）
 * @author CH
 * @since 4.0.0.51
 */
public record SqlTransferCapability(
        boolean select,
        boolean insert,
        boolean update,
        boolean delete,
        boolean predicate,
        boolean sort,
        boolean paging,
        String note) {

    /**
     * 紧凑构造器：说明为空时给默认文案。
     */
    public SqlTransferCapability {
        note = note == null ? "" : note;
    }

    /**
     * 全支持（带说明）。
     *
     * @param note 能力说明
     * @return 能力声明
     */
    public static SqlTransferCapability all(String note) {
        return new SqlTransferCapability(true, true, true, true, true, true, true, note);
    }

    /**
     * 只读（不支持任何写语句）。
     *
     * @param sort   是否支持排序
     * @param paging 是否支持分页
     * @param note   能力说明
     * @return 能力声明
     */
    public static SqlTransferCapability readOnly(boolean sort, boolean paging, String note) {
        return new SqlTransferCapability(true, false, false, false, true, sort, paging, note);
    }

    /**
     * 判断某种语句类型是否支持。
     *
     * @param type 语句类型
     * @return 支持返回 true
     */
    public boolean supports(SqlTransferStatement.Type type) {
        return switch (type) {
            case SELECT -> select;
            case INSERT -> insert;
            case UPDATE -> update;
            case DELETE -> delete;
        };
    }

    /**
     * 校验语句类型与子句能力，不支持时抛异常。
     *
     * @param statement 待转换语句
     * @throws UnsupportedOperationException 语句或子句不被目标语言支持
     */
    public void check(SqlTransferStatement statement) {
        if (!supports(statement.type())) {
            throw new UnsupportedOperationException("目标语言不支持 "
                    + statement.type() + " 语句" + reason());
        }
        if (statement.hasWhere() && !predicate) {
            throw new UnsupportedOperationException("目标语言不支持 WHERE 条件" + reason());
        }
        if (!statement.sorts().isEmpty() && !sort) {
            throw new UnsupportedOperationException("目标语言不支持 ORDER BY（列="
                    + statement.sorts() + "）" + reason());
        }
        if (statement.hasPaging() && !paging) {
            throw new UnsupportedOperationException("目标语言不支持 LIMIT/OFFSET" + reason());
        }
    }

    /**
     * 拼接说明后缀。
     *
     * @return 说明后缀（无说明时为空串）
     */
    private String reason() {
        return note.isBlank() ? "" : "：" + note;
    }
}
