package com.chua.common.support.lang.datasource.ast;

import java.util.List;

/**
 * AST 解析 SPI 契约。
 *
 * <p>一种语言一个实现（{@code @Spi("sql")} / {@code @Spi("cql")} / {@code @Spi("gql")}），
 * 索引写 {@code META-INF/extensions/com.chua.datasource.support.ast.AstParser}。
 * 参数占位符在解析阶段保留为 {@link AstExpr.Parameter}，不做字面量代回。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
public interface AstParser {

    /**
     * 语言标识。
     *
     * @return 语言名
     */
    String language();

    /**
     * 解析语句。
     *
     * @param statement 目标语言文本
     * @param parameters 绑定参数列表（仅用于个数校验，不代回表达式）
     * @return 自有 AST 语句
     */
    AstStatement parse(String statement, List<Object> parameters);

    /**
     * 解析语句（无参数）。
     *
     * @param statement 目标语言文本
     * @return 自有 AST 语句
     */
    default AstStatement parse(String statement) {
        return parse(statement, List.of());
    }
}
