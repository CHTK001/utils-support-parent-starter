package com.chua.redis.support.engine;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.SqlExpressionParser;
import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;

import java.util.List;

/**
 * SQL WHERE 子句 → RediSearch 过滤器适配器。
 *
 * <p>具体的 RediSearch 语法只存在于 {@link RediSearchTransferConnector} 一处：
 * 本类负责把「SQL WHERE 文本 + 顺序参数」换成表达式树，再交给转换器渲染，
 * 引擎侧不再保留第二份手写语法。</p>
 *
 * <p>占位符 {@code ?} 在解析前按顺序替换成字面量；字符串内的 {@code ?} 不受影响。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class RediSearchQueryConverter {

    /**
     * 表达式解析器（无状态，可共享）。
     */
    private static final SqlExpressionParser PARSER = new SqlExpressionParser();

    /**
     * RediSearch 转换器。
     */
    private final SqlTransferConnector connector = SqlTransferConnectors.of("redisearch");

    /**
     * 将 SQL WHERE 子句转换为 RediSearch 查询语法。
     *
     * @param sqlWhere SQL WHERE 子句
     * @param params   参数列表
     * @return RediSearch 查询字符串
     */
    public String convertToQuery(String sqlWhere, List<Object> params) {
        if (sqlWhere == null || sqlWhere.trim().isEmpty()) {
            return "*";
        }
        String where = sqlWhere.trim();
        if (where.toUpperCase(java.util.Locale.ROOT).startsWith("WHERE ")) {
            where = where.substring(6).trim();
        }
        if (where.isEmpty()) {
            return "*";
        }
        BTreeNode tree = PARSER.parse(bind(where, params));
        return connector.translatePredicate(tree).statement();
    }

    /**
     * 把 {@code ?} 按顺序替换成字面量。
     *
     * @param where  条件文本
     * @param params 参数列表
     * @return 已绑定字面量的条件文本
     */
    private String bind(String where, List<Object> params) {
        List<Object> values = params == null ? List.of() : params;
        StringBuilder sb = new StringBuilder(where.length());
        int index = 0;
        boolean quoted = false;
        for (int i = 0; i < where.length(); i++) {
            char ch = where.charAt(i);
            if (ch == '\'') {
                quoted = !quoted;
                sb.append(ch);
                continue;
            }
            if (!quoted && ch == '?') {
                if (index >= values.size()) {
                    throw new IllegalArgumentException("SQL 条件参数不足: " + where);
                }
                sb.append(SqlStatements.literal(values.get(index++)));
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }
}
