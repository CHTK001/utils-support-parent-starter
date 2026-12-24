package com.chua.datasource.support.jsonsql;

import com.chua.common.support.lang.datasource.engine.SqlInvocation;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;

import java.util.Objects;

/**
 * JSON→SQL 编译结果。
 *
 * @param statement  SQL 语义中间模型（单表部分，供转换与审计；含 JOIN / 子查询时为 null）
 * @param invocation 真正执行的参数化 SQL 与绑定参数
 * @author CH
 * @since 4.0.0.56
 */
public record JsonSqlPlan(SqlTransferStatement statement, SqlInvocation invocation) {

    /**
     * 紧凑构造器：调用请求不能为空。
     */
    public JsonSqlPlan {
        Objects.requireNonNull(invocation, "SQL 调用请求不能为空");
    }
}
