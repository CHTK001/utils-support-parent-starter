package com.chua.common.support.lang.datasource.ast;

import java.util.List;
import java.util.Map;

/**
 * 自有轻量 AST 语句节点。
 *
 * @author CH
 * @since 4.0.0.56
 */
public sealed interface AstStatement
        permits AstStatement.Select, AstStatement.Insert,
                AstStatement.Update, AstStatement.Delete {

    /**
     * 投影项。
     *
     * @param expr  表达式
     * @param alias 可选别名
     */
    record Projection(AstExpr expr, String alias) {
    }

    /**
     * 排序项。
     *
     * @param expr 表达式
     * @param desc 是否降序
     */
    record Order(AstExpr expr, boolean desc) {
    }

    /**
     * JOIN 子句。
     *
     * @param kind  关联符号 &gt; / &lt; / &lt;&gt; / &gt;&lt;
     * @param table 逻辑表名
     * @param alias 可选表别名
     * @param on    ON 条件
     */
    record Join(String kind, String table, String alias, AstPredicate on) {
    }

    /**
     * 查询。
     *
     * @param table      逻辑表名
     * @param alias      可选表别名
     * @param projections 投影（空表示 *）
     * @param joins      JOIN 列表
     * @param where      WHERE 条件
     * @param groupBy    分组表达式
     * @param having     HAVING 条件
     * @param orderBy    排序
     * @param limit      上限，0 表示未声明
     * @param offset     偏移，0 表示未声明
     */
    record Select(String table, String alias, List<Projection> projections, List<Join> joins,
                  AstPredicate where, List<AstExpr> groupBy, AstPredicate having,
                  List<Order> orderBy, int limit, int offset) implements AstStatement {

        /**
         * 兼容无别名构造器。
         */
        public Select(String table, List<Projection> projections, List<Join> joins,
                      AstPredicate where, List<AstExpr> groupBy, AstPredicate having,
                      List<Order> orderBy, int limit, int offset) {
            this(table, null, projections, joins, where, groupBy, having, orderBy, limit, offset);
        }

        /**
         * 紧凑构造器：集合防御性拷贝。
         */
        public Select {
            projections = List.copyOf(projections);
            joins = List.copyOf(joins);
            groupBy = List.copyOf(groupBy);
            orderBy = List.copyOf(orderBy);
        }
    }

    /**
     * 新增。
     *
     * @param table   逻辑表名
     * @param columns 列名
     * @param rows    值行（每行为表达式列表）
     */
    record Insert(String table, List<String> columns, List<List<AstExpr>> rows) implements AstStatement {

        /**
         * 紧凑构造器：防御性拷贝。
         */
        public Insert {
            columns = List.copyOf(columns);
            rows = rows.stream().map(List::copyOf).toList();
        }
    }

    /**
     * 修改。
     *
     * @param table      逻辑表名
     * @param assignments 赋值（有序）
     * @param where      WHERE 条件
     */
    record Update(String table, Map<String, AstExpr> assignments, AstPredicate where) implements AstStatement {

        /**
         * 紧凑构造器：有序不可变拷贝。
         */
        public Update {
            assignments = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(assignments));
        }
    }

    /**
     * 删除。
     *
     * @param table 逻辑表名
     * @param where WHERE 条件
     */
    record Delete(String table, AstPredicate where) implements AstStatement {
    }
}
