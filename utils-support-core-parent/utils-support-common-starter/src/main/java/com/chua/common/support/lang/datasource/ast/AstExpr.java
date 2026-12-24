package com.chua.common.support.lang.datasource.ast;

import java.util.List;

/**
 * 自有轻量 AST 表达式节点。
 *
 * <p>参数占位保留为 {@link Parameter} 节点，解析与渲染全程不把参数代回字面量文本。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
public sealed interface AstExpr
        permits AstExpr.Column, AstExpr.Literal, AstExpr.Parameter,
                AstExpr.Star, AstExpr.Function, AstExpr.SubQuery, AstExpr.Binary {

    /**
     * 列引用。
     *
     * @param table 可选表/别名限定
     * @param name  列名
     */
    record Column(String table, String name) implements AstExpr {

        /**
         * 构造裸列引用。
         *
         * @param name 列名
         */
        public Column(String name) {
            this(null, name);
        }
    }

    /**
     * 字面量（不含参数占位）。
     *
     * @param value 值
     */
    record Literal(Object value) implements AstExpr {
    }

    /**
     * 参数占位（按下标从参数列表取值）。
     *
     * @param index 参数下标
     */
    record Parameter(int index) implements AstExpr {
    }

    /**
     * 星号（{@code COUNT(*)} 或 {@code SELECT *}）。
     */
    record Star() implements AstExpr {
    }

    /**
     * 函数调用。
     *
     * @param name 函数名
     * @param args 参数
     */
    record Function(String name, List<AstExpr> args) implements AstExpr {

        /**
         * 紧凑构造器：防御性拷贝。
         */
        public Function {
            args = List.copyOf(args);
        }
    }

    /**
     * 子查询表达式。
     *
     * @param statement 子查询语句
     */
    record SubQuery(AstStatement statement) implements AstExpr {
    }

    /**
     * 算术/拼接二元表达式（如函数参数中的 {@code age - ?}）。
     *
     * @param op    运算符（+ - * /）
     * @param left  左操作数
     * @param right 右操作数
     */
    record Binary(String op, AstExpr left, AstExpr right) implements AstExpr {
    }
}
