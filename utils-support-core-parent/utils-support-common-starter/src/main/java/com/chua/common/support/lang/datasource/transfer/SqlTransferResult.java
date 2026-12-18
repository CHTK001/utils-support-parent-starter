package com.chua.common.support.lang.datasource.transfer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一次语言转换的结果：目标语言标识、目标语言文本、以及文本中按序引用的参数。
 *
 * <p>{@code statement} 的具体形态由目标语言决定，各转换器在自己的 javadoc 里写明：</p>
 * <ul>
 *   <li>{@code cypher} — 完整 Cypher 语句，参数以 {@code $pN} 引用；</li>
 *   <li>{@code redisearch} — 完整命令，如 {@code FT.SEARCH idx "@name:{tom}" LIMIT 0 10}；</li>
 *   <li>{@code solr} — 查询参数串，如 {@code q=name:tom&sort=age desc&start=0&rows=10}；
 *       INSERT/UPDATE/DELETE 为 Solr JSON 更新文档；</li>
 *   <li>{@code es} — ES 搜索/更新/删除的请求体 JSON；INSERT 为 bulk NDJSON（每行一条）；</li>
 *   <li>{@code lucene} — Lucene 查询表达式，如 {@code +name:tom +age:[18 TO 60]}。</li>
 * </ul>
 *
 * @param language   目标语言标识（{@code cypher}/{@code redisearch}/{@code solr}/{@code es}/{@code lucene}）
 * @param statement  目标语言文本
 * @param parameters 文本按序引用的参数值（不引用参数时为空）
 * @author CH
 * @since 4.0.0.51
 */
public record SqlTransferResult(String language, String statement, List<Object> parameters) {

    /**
     * 紧凑构造器：参数做允许 null 的不可变拷贝。
     */
    public SqlTransferResult {
        if (language == null || language.isBlank()) {
            throw new IllegalArgumentException("目标语言不能为空");
        }
        if (statement == null) {
            throw new IllegalArgumentException("目标语言文本不能为空");
        }
        if (parameters == null || parameters.isEmpty()) {
            parameters = List.of();
        } else {
            parameters = Collections.unmodifiableList(new ArrayList<>(parameters));
        }
    }

    /**
     * 构造不携带参数的结果。
     *
     * @param language  目标语言
     * @param statement 目标语言文本
     * @return 转换结果
     */
    public static SqlTransferResult of(String language, String statement) {
        return new SqlTransferResult(language, statement, List.of());
    }

    /**
     * 构造携带参数的结果。
     *
     * @param language   目标语言
     * @param statement  目标语言文本
     * @param parameters 参数值
     * @return 转换结果
     */
    public static SqlTransferResult of(String language, String statement, List<Object> parameters) {
        return new SqlTransferResult(language, statement, parameters);
    }
}
