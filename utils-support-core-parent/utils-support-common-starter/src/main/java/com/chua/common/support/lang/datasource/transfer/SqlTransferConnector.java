package com.chua.common.support.lang.datasource.transfer;

/**
 * SQL 与目标查询语言的双向转换连接器 SPI。
 *
 * <p>本接口是「SQL 2 目标语言 / 目标语言 2 SQL」的唯一入口：</p>
 * <ul>
 *   <li>正向：{@link #translate(SqlTransferStatement)} 把可移植语句渲染成目标语言文本，
 *       {@link #translateSql(String)} 是「SQL 文本进、目标语言出」的便捷入口；</li>
 *   <li>反向：{@link #reverse(String)} 把目标语言文本还原成可移植语句，
 *       {@link #toSql(String)} 是「目标语言进、SQL 出」的便捷入口。</li>
 * </ul>
 *
 * <p>实现按「一个目标语言一个实现」注册：{@code @Spi("cypher")} 等，
 * 并在实现所在模块登记 {@code META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector}。
 * 契约与门户留在本模块，实现落在各目标语言自己的 starter（Neo4j / Redis / Solr / Elasticsearch / Lucene），
 * 既满足「实现在自己的业务模块」，也让 Engine 能同模块直接复用同一份转换逻辑。</p>
 *
 * <p>实现约束：</p>
 * <ul>
 *   <li>不支持的语句/子句一律抛 {@link UnsupportedOperationException}（由
 *       {@link SqlTransferCapability#check(SqlTransferStatement)} 统一校验），禁止静默忽略子句；</li>
 *   <li>目标语言文本必须是可直接交给对应驱动/客户端的形态（Cypher 原样执行、Solr 参数串可直接 set、
 *       ES 请求体可直接 withJson、Lucene 表达式可直接 parse）；</li>
 *   <li>参数化优先：能参数化的目标语言一律参数化（如 Cypher 的 {@code $p0}），
 *       参数值通过 {@link SqlTransferResult#parameters()} 按序返回。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SqlTransferConnector {

    /**
     * 目标语言标识。
     *
     * @return 语言标识（{@code cypher}/{@code redisearch}/{@code solr}/{@code es}/{@code lucene}）
     */
    String language();

    /**
     * 能力声明。
     *
     * @return 能力声明
     */
    SqlTransferCapability capability();

    /**
     * 正向转换：可移植语句 → 目标语言文本。
     *
     * @param statement 可移植语句
     * @return 目标语言文本与参数
     * @throws UnsupportedOperationException 语句或子句不被目标语言支持
     */
    SqlTransferResult translate(SqlTransferStatement statement);

    /**
     * 只转换 WHERE 条件树为目标语言过滤片段。
     *
     * <p>该能力是可选扩展：只支持完整语句转换的实现保留默认拒绝；支持 Engine
     * 条件列表直接渲染的实现应覆写本方法并返回同一目标语言的过滤表达式。</p>
     *
     * @param predicate 条件树；null 表示无条件
     * @return 目标语言过滤片段与参数
     * @throws UnsupportedOperationException 该转换器不提供独立过滤片段
     */
    default SqlTransferResult translatePredicate(com.chua.common.support.lang.ast.BTreeNode predicate) {
        throw new UnsupportedOperationException("转换器 " + language() + " 不支持独立 WHERE 条件转换");
    }

    /**
     * 反向转换：目标语言结果（文本 + 参数）→ 可移植语句。
     *
     * <p>参数化目标语言（如 Cypher 的 {@code $p0}）必须把参数一起传进来，
     * 只凭文本无法还原取值。</p>
     *
     * @param result 目标语言文本与参数
     * @return 可移植语句
     * @throws IllegalArgumentException 文本无法解析
     */
    SqlTransferStatement reverse(SqlTransferResult result);

    /**
     * 反向转换：无参数目标语言文本 → 可移植语句。
     *
     * @param nativeStatement 目标语言文本
     * @return 可移植语句
     */
    default SqlTransferStatement reverse(String nativeStatement) {
        return reverse(SqlTransferResult.of(language(), nativeStatement));
    }

    /**
     * 便捷入口：SQL 文本 → 目标语言。
     *
     * @param sql 单表 SQL（SELECT/INSERT/UPDATE/DELETE）
     * @return 目标语言文本与参数
     */
    default SqlTransferResult translateSql(String sql) {
        return translate(SqlStatements.parse(sql));
    }

    /**
     * 便捷入口：目标语言 → SQL 文本。
     *
     * @param nativeStatement 目标语言文本
     * @return 单表 SQL
     */
    default String toSql(String nativeStatement) {
        return SqlStatements.write(reverse(nativeStatement));
    }

    /**
     * 便捷入口：目标语言结果（含参数）→ SQL 文本。
     *
     * @param result 目标语言文本与参数
     * @return 单表 SQL
     */
    default String toSql(SqlTransferResult result) {
        return SqlStatements.write(reverse(result));
    }
}
