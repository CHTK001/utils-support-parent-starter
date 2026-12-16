package com.chua.common.support.lang.datasource.meta;

import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;

import java.util.List;

/**
 * 搜索引擎 SPI 接口。
 * <p>
 * 抽象搜索引擎的通用能力，与 {@link MetaSearch} 的区别在于：
 * </p>
 * <ul>
 *   <li>{@link MetaSearch} — 面向用户的元数据操作接口（链式 API）</li>
 *   <li>{@link SearchEngine} — 面向引擎实现的底层能力接口</li>
 * </ul>
 * <p>
 * 各搜索引擎通过实现此接口暴露底层能力，再由 {@link MetaSearch} 封装为统一的链式 API。
 * </p>
 * <p>
 * <b>推荐用法是走 {@code MetaData#search()} 链式 API</b>，由各引擎的
 * {@code MetaData} 实现负责注入底层客户端；本 SPI 只在需要绕过链式 API 操作
 * 底层索引时才直接使用。
 * </p>
 * <p>
 * <b>直接使用 SPI 时必须用带构造参数的取法</b>：本接口所有实现都是构造器注入
 * （接收所属引擎或 {@code DataSource}），没有任何实现提供无参构造，因此
 * {@code getExtension(name)} 会返回 {@code null}（实测确认），必须写成：
 * </p>
 * <pre>{@code
 * // 推荐：经引擎元数据拿链式 API
 * SearchIndexDef idx = engine.meta().search().create("product").execute();
 *
 * // 高级用法：直接取 SPI 实现，注意必须传构造参数
 * SearchEngine searchEngine =
 *         ServiceProvider.of(SearchEngine.class).getNewExtension("elasticsearch", elasticsearchEngine);
 * List<String> indexes = searchEngine.listIndexes();
 * SearchIndexDef def = searchEngine.getIndex("product");
 * searchEngine.createIndex(def);
 * }</pre>
 * <p>
 * 已注册的扩展键与其构造参数类型（键名即各实现的 {@link #type()}）：
 * </p>
 * <ul>
 *   <li>{@code h2} → 构造参数为所属 H2 引擎</li>
 *   <li>{@code sqlite} → 构造参数为所属 Sqlite 引擎</li>
 *   <li>{@code elasticsearch} → 构造参数为所属 Elasticsearch 引擎</li>
 *   <li>{@code solr} → 构造参数为所属 Solr 引擎</li>
 *   <li>{@code redis} → 构造参数为所属 RediSearch 引擎</li>
 *   <li>{@code lucene} → 构造参数为所属 Lucene 引擎</li>
 *   <li>{@code mysql} → 构造参数为 {@code DataSource}（而非引擎）</li>
 * </ul>
 * </p>
 * <p>
 * 未注册到本 SPI 的实现（各数据库的 {@code *MetaSearch}）请经 {@code MetaData#search()} 使用。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public interface SearchEngine {

    /**
     * 返回搜索引擎类型标识（SPI 扩展键）。
     *
     * @return 类型名（如 {@code elasticsearch}、{@code solr}、{@code redis}）
     */
    String type();

    /**
     * 列出所有索引名。
     *
     * @return 索引名列表
     */
    List<String> listIndexes();

    /**
     * 获取索引定义（含字段、映射、设置）。
     *
     * @param indexName 索引名
     * @return 索引定义
     */
    SearchIndexDef getIndex(String indexName);

    /**
     * 创建索引。
     *
     * @param indexDef 索引定义
     * @return true 创建成功
     */
    boolean createIndex(SearchIndexDef indexDef);

    /**
     * 删除索引。
     *
     * @param indexName 索引名
     * @return true 删除成功
     */
    boolean deleteIndex(String indexName);

    /**
     * 获取底层客户端实例（用于高级操作）。
     *
     * @return 客户端对象（类型因搜索引擎而异）
     */
    Object getClient();
}
