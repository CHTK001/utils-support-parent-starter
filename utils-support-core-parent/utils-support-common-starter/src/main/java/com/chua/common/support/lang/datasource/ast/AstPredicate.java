package com.chua.common.support.lang.datasource.ast;

import java.util.List;

/**
 * 自有轻量 AST 条件节点。
 *
 * @author CH
 * @since 4.0.0.56
 */
public sealed interface AstPredicate
        permits AstPredicate.Compare, AstPredicate.In, AstPredicate.Between,
                AstPredicate.IsNull, AstPredicate.Logic, AstPredicate.Exists {

    /**
     * 二元比较。
     *
     * @param op    比较符（= &lt;&gt; &gt; &gt;= &lt; &lt;= LIKE）
     * @param left  左表达式
     * @param right 右表达式
     */
    record Compare(String op, AstExpr left, AstExpr right) implements AstPredicate {
    }

    /**
     * IN / NOT IN。
     *
     * @param expr    左侧表达式
     * @param values  取值表达式（{@link AstExpr.SubQuery} 或字面量/参数集合）
     * @param negated 是否 NOT IN
     */
    record In(AstExpr expr, AstExpr values, boolean negated) implements AstPredicate {
    }

    /**
     * 区间判断。
     *
     * @param expr           左侧表达式
     * @param lower          下界
     * @param upper          上界
     * @param lowerInclusive 下界是否包含
     * @param upperInclusive 上界是否包含
     * @param negated        是否取反
     */
    record Between(AstExpr expr, AstExpr lower, AstExpr upper,
                   boolean lowerInclusive, boolean upperInclusive, boolean negated) implements AstPredicate {
    }

    /**
     * 空值判断。
     *
     * @param expr    表达式
     * @param negated 是否 IS NOT NULL
     */
    record IsNull(AstExpr expr, boolean negated) implements AstPredicate {
    }

    /**
     * 逻辑组合。
     *
     * @param op    AND / OR / NOT
     * @param items 子条件（NOT 时仅一个）
     */
    record Logic(String op, List<AstPredicate> items) implements AstPredicate {

        /**
         * 紧凑构造器：防御性拷贝。
         */
        public Logic {
            items = List.copyOf(items);
        }
    }

    /**
     * EXISTS / NOT EXISTS。
     *
     * @param statement 子查询
     * @param negated   是否 NOT EXISTS
     */
    record Exists(AstStatement statement, boolean negated) implements AstPredicate {
    }
}
