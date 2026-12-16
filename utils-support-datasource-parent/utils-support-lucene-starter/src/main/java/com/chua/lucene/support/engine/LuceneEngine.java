package com.chua.lucene.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.SqlExpressionParser;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.search.FulltextSearch;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.lang.datasource.page.Page;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.datasource.support.engine.MemoryWhereParser;
import com.chua.lucene.support.converter.EntityDocumentConverter;
import lombok.extern.slf4j.Slf4j;

import com.chua.common.support.converter.Converter;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.FloatPoint;
import org.apache.lucene.document.DoublePoint;
import org.apache.lucene.document.TextField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexNotFoundException;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.*;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.analysis.standard.StandardAnalyzer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.chua.common.support.utils.StringUtils;

/**
 * 基于 Apache Lucene 的内存搜索引擎。
 * <p>
 * Luceneengine 继承自 {@link AbstractEngine}，将 SQL 风格的 WHERE 条件通过
 * {@link SqlExpressionParser} 解析为 AST，再转换为 Lucene {@link Query} 执行搜索。
 * </p>
 * <h2>核心架构</h2>
 * <pre>{@code
 * Engine API  →  LambdaQueryWrapper  →  WHERE 子句字符串 + 参数列表
 *                    ↓
 *           SqlExpressionParser.parse()  →  BTreeNode (AST)
 *                    ↓
 *              BTreeNode → Lucene Query（按字段类型构建）
 *                    ↓
 *              IndexSearcher.search(Query, N)
 *                    ↓
 *              TopDocs → Document[] → List<T>
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 * @see AbstractEngine
 * @see SqlExpressionParser
 * @see IndexSearcher
 */
 @Spi("lucene")
 @Slf4j
  public class LuceneEngine extends AbstractEngine implements FulltextSearch {

     /**
     * 未指定 limit 时索引路径的默认最大返回文档数。
     */
    private static final int DEFAULT_SEARCH_SIZE = 10000;

    /**
     * SET 子句赋值对解析模式：{@code col = ?}。
     */
    private static final java.util.regex.Pattern SET_ASSIGNMENT =
            java.util.regex.Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\\?");

    /**
      * Lucene 索引目录映射表，键为表名，值为 目录 实例。
      */
    private final Map<String, Directory> indexDirectories = new ConcurrentHashMap<>();

    /**
     * 门户侧声明的字段类型（Lucene 不保存字段类型），键为表名，值为「字段名 → 类型」。
     * <p>必须保序：门户按声明顺序回读字段，`ConcurrentHashMap` 会打乱顺序，
     * 因此用同步的 `LinkedHashMap`（写入极少，读多写少）。</p>
     */
    private final Map<String, Map<String, String>> declaredFields =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>());

    /**
     * 默认索引目录名称。
     */
    private String defaultIndexName;

    /**
     * SQL 表达式解析器，将 SQL WHERE 子句解析为 AST。
     */
    private final SqlExpressionParser sqlParser = new SqlExpressionParser();

    /**
     * Lucene 分析器，用于全文检索。
     */
    private final StandardAnalyzer analyzer = new StandardAnalyzer();

    /**
     * 构造 Lucene 引擎，使用内存目录存储索引。
     */
    public LuceneEngine() {
        this(null);
    }

    /**
     * 构造 Lucene 引擎，指定索引根目录。
     * <p>如果指定了目录路径，索引数据持久化到文件系统；
     * 如果为 空，使用 byte缓冲目录（内存）。</p>
     *
     * @param indexPath 索引根目录路径，空 表示内存目录
     */
    public LuceneEngine(Path indexPath) {
        this.indexPath = indexPath;
    }

    /**
     * 索引根目录路径，空 表示使用内存目录
     */
    private final Path indexPath;

    // ==================== Engine 接口实现 ====================

    /**
     * 添加一个数据源到引擎。
     * <p>内存引擎不依赖 JDBC 数据源，此方法仅用于兼容 Engine 接口。</p>
     *
     * @param name       数据源名称
     * @param dataSource 数据源封装实例
     * @param <T>        底层源类型
     * @return this
     */
    @Override
    public <T> Engine addDataSource(String name, EngineDataSource<T> dataSource) {
        dataSources.put(name, (EngineDataSource<Object>) dataSource);
        if (defaultDataSourceName == null) {
            defaultDataSourceName = name;
        }
        return this;
    }

    /**
     * 设置默认数据源名称。
     *
     * @param name 数据源名称
     * @return this
     */
    @Override
    public Engine setDefaultDataSourceName(String name) {
        this.defaultDataSourceName = name;
        return this;
    }

    /**
     * 获取指定数据源的 SQL 执行器。
     * <p>Lucene 引擎不使用 JDBC，始终返回 null。</p>
     *
     * @param dataSourceName 数据源名称
     * @return null
     */
    @Override
    public SqlExecutor getExecutor(String dataSourceName) {
        return null;
    }

    /**
     * 获取默认数据源的 SQL 执行器。
     * <p>Lucene 引擎不使用 JDBC，始终返回 null。</p>
     *
     * @return null
     */
    @Override
    public SqlExecutor getExecutor() {
        return null;
    }

    /**
     * 根据名称获取数据源封装对象。
     *
     * @param name 数据源名称
     * @param <T>  底层源类型
     * @return 数据源封装实例，不存在则返回 空
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> EngineDataSource<T> getDataSource(String name) {
        return (EngineDataSource<T>) dataSources.get(name);
    }

    /**
     * 获取默认数据源封装对象。
     *
     * @param <T> 底层源类型
     * @return 默认数据源封装实例
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> EngineDataSource<T> getDataSource() {
        return (EngineDataSource<T>) dataSources.get(defaultDataSourceName);
    }

    /**
     * 获取指定数据源的方言。
     * <p>Lucene 引擎不需要 SQL 方言，始终返回 null。</p>
     *
     * @param dataSourceName 数据源名称
     * @return null
     */
    @Override
    public Dialect getDialect(String dataSourceName) {
        return null;
    }

    /**
     * 关闭引擎，释放所有索引目录资源。
     * <p>索引目录由本类持有，故先委托父类置位关闭标记（父类 close 幂等），
     * 再释放目录；关闭后 {@link #isClosed()} 为 true，
     * 且父类的 {@code ensureOpen} 会拒绝后续写入。</p>
     */
    @Override
    public void close() {
        super.close();
        for (Directory dir : indexDirectories.values()) {
            try {
                dir.close();
            } catch (IOException e) {
                // ignore
            }
        }
        indexDirectories.clear();
        declaredFields.clear();
        dataSources.clear();
    }

    // ==================== Lucene 索引操作 ====================

    /**
     * 将实体对象列表索引到 Lucene 索引中。
     * <p>
     * 根据实体类名确定表名（驼峰转下划线），在对应的索引目录中写入文档。
     * 如果该表首次被索引，会自动创建 目录。
     * </p>
     *
     * @param entityClass 实体类类型
     * @param entities    实体对象列表
     * @param <T>         实体类型
     */
    @SuppressWarnings("unchecked")
    public <T> void index(Class<T> entityClass, List<T> entities) {
        String tableName = getTableName(entityClass);
        Directory directory = getOrCreateDirectory(tableName);
        try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
            for (T entity : entities) {
                Document doc = EntityDocumentConverter.toDocument(entity);
                writer.addDocument(doc);
            }
            writer.commit();
        } catch (IOException e) {
            throw new RuntimeException("索引失败: " + tableName, e);
        }
    }

    /**
     * 执行全文搜索。
     * <p>
     * 使用 Lucene 默认的 查询parser 解析搜索字符串，在指定表的索引中搜索。
     * </p>
     *
     * @param entityClass 实体类类型
     * @param queryString 搜索查询字符串
     * @param <T>         实体类型
     * @return 匹配的实体列表
     */
    @SuppressWarnings("unchecked")
    public <T> List<T> search(Class<T> entityClass, String queryString) {
        String tableName = getTableName(entityClass);
        Directory directory = indexDirectories.get(tableName);
        if (directory == null || !hasCommittedIndex(directory)) {
            return Collections.emptyList();
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            org.apache.lucene.queryparser.classic.QueryParser parser =
                    new org.apache.lucene.queryparser.classic.QueryParser(LuceneFields.CONTENT, analyzer);
            Query query = parser.parse(queryString);
            TopDocs topDocs = searcher.search(query, 1000);
            return documentToEntities(reader, topDocs.scoreDocs, entityClass);
        } catch (Exception e) {
            throw new RuntimeException("搜索失败: " + queryString, e);
        }
    }

    /**
     * 执行结构化搜索（使用 WHERE 条件转换的 Lucene 查询）。
     *
     * @param tableName  表名
     * @param luceneQuery  Lucene 查询（由 whereclause转换器 生成）
     * @param entityClass 实体类类型
     * @param <T>         实体类型
     * @return 匹配的实体列表
     */
    @SuppressWarnings("unchecked")
    public <T> List<T> search(String tableName, Query luceneQuery, Class<T> entityClass) {
        Directory directory = indexDirectories.get(tableName);
        if (directory == null || !hasCommittedIndex(directory)) {
            return Collections.emptyList();
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            TopDocs topDocs = searcher.search(luceneQuery, 1000);
            return documentToEntities(reader, topDocs.scoreDocs, entityClass);
        } catch (IOException e) {
            throw new RuntimeException("搜索失败", e);
        }
    }

    // ==================== FulltextSearch 接口实现 ==================

    /**
     * 为指定实体类确保全文索引目录存在。
     * <p>Lucene 的全文索引在调用 {@link #index(Class, List)} 写入文档时自动构建，
     * 此方法仅用于提前初始化索引目录，避免首次搜索时才创建。</p>
     *
     * @param entityClass 实体类类型
     * @param fieldNames 需要建立全文索引的字段名称（Lucene 引擎暂按实体全字段索引，此参数保留以兼容接口）
     * @param <T> 实体类型
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> void createFulltextIndex(Class<T> entityClass, String... fieldNames) {
        getOrCreateDirectory(getTableName(entityClass));
    }

    /**
     * 执行全文检索（符合 {@link FulltextSearch} 接口约定）。
     * <p>委托给 {@link #search(Class, String)} 执行。</p>
     *
     * @param query 搜索关键词
     * @param entityClass 实体类类型
     * @param <T> 实体类型
     * @return 匹配的实体列表
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> search(String query, Class<T> entityClass) {
        return search(entityClass, query);
    }

    /**
     * 执行全文检索（带结果数量限制）。
     * <p>委托给 {@link #search(Class, String)} 执行，并按 limit 截断结果。</p>
     *
     * @param query 搜索关键词
     * @param entityClass 实体类类型
     * @param limit 最大返回条数
     * @param <T> 实体类型
     * @return 匹配的实体列表
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> search(String query, Class<T> entityClass, int limit) {
        List<T> results = search(entityClass, query);
        if (results.size() > limit) {
            return results.subList(0, limit);
        }
        return results;
    }

    /**
     * 删除指定实体类的全文索引。
     * <p>关闭并移除对应的索引目录。</p>
     *
     * @param entityClass 实体类类型
     * @param fieldNames 需要删除索引的字段名称（Lucene 引擎按表级删除，此参数保留以兼容接口）
     * @param <T> 实体类型
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> void dropFulltextIndex(Class<T> entityClass, String... fieldNames) {
        String tableName = getTableName(entityClass);
        Directory directory = indexDirectories.remove(tableName);
        if (directory != null) {
            try {
                directory.close();
            } catch (IOException e) {
                // ignore
            }
        }
    }

    // ==================== 分页结构化搜索 ====================

    /**
     * 执行分页结构化搜索。
     *
     * @param tableName  表名
     * @param luceneQuery  Lucene 查询
     * @param pageNum    页码
     * @param pageSize   每页大小
     * @param entityClass 实体类类型
     * @param <T>        实体类型
     * @return 分页结果
     */
    @SuppressWarnings("unchecked")
    public <T> Page<T> searchPage(String tableName, Query luceneQuery,
                                  int pageNum, int pageSize, Class<T> entityClass) {
        Directory directory = indexDirectories.get(tableName);
        if (directory == null || !hasCommittedIndex(directory)) {
            return new Page<>(pageNum, pageSize, 0, Collections.emptyList());
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            long need = (long) pageNum * pageSize;
            int n = (int) Math.min(need, Integer.MAX_VALUE);
            TopDocs topDocs = searcher.search(luceneQuery, n);
            long total = topDocs.totalHits.value;
            long fromL = (long) (pageNum - 1) * pageSize;
            int from = (int) Math.min(fromL, Integer.MAX_VALUE);
            int to = (int) Math.min((long) from + pageSize, total);
            ScoreDoc[] allDocs = topDocs.scoreDocs;
            List<Document> docs = Wraps.list();
            for (int i = from; i < to && i < allDocs.length; i++) {
                docs.add(reader.document(allDocs[i].doc));
            }
            List<T> records = Wraps.list();
            for (Document doc : docs) {
                T entity = EntityDocumentConverter.toEntity(doc, entityClass);
                if (entity != null) {
                    records.add(entity);
                }
            }
            return new Page<>(pageNum, pageSize, total, records);
        } catch (IOException e) {
            throw new RuntimeException("分页搜索失败", e);
        }
    }

    /**
     * 分组By
     *
     * @param entityClass 实体类
     * @param groupByCols 群体bycols
     * @return 群体by的结果
     */
    @SafeVarargs
    public final <T> GroupByQueryWrapper<T> groupBy(Class<T> entityClass, String... groupByCols) {
        return new GroupByQueryWrapper<>(this, entityClass, groupByCols);
    }

    // ==================== GROUP BY wrapper ====================

    public static final class GroupByQueryWrapper<T> {

        /**
         * 引擎
        */
        private final LuceneEngine engine;
        /**
         * Entityclass
        */
        private final Class<T> entityClass;
        /**
         * 分组bycols
        */
        private final List<String> groupByCols = Wraps.list();
        /**
         * Where
        */
        private String where;
        /**
         * 参数
        */
        private Object[] params;
        /**
         * 排序col
        */
        private String sortCol;
        /**
         * 排序asc
        */
        private boolean sortAsc = true;

        /**
         * Group By Query Wrapper
         * @param engine 参数
         * @param entityClass 参数
         * @param groupByCols 参数
         * @return 返回值
        */
        GroupByQueryWrapper(LuceneEngine engine, Class<T> entityClass, String... groupByCols) {
            this.engine = engine;
            this.entityClass = entityClass;
            if (groupByCols != null) {
                for (String c : groupByCols) {
                    if (StringUtils.isNotEmpty(c)) {
                        this.groupByCols.add(c);
                    }
                }
            }
        }

        /**
         * Where
         *
         * @param where where
         * @param params 参数
         * @return where的结果
         */
        public GroupByQueryWrapper<T> where(String where, Object... params) {
            this.where = where;
            this.params = params;
            return this;
        }

        /**
         * 订单by
         *
         * @param col col
         * @param asc asc
         * @return 订单by的结果
         */
        public GroupByQueryWrapper<T> orderBy(String col, boolean asc) {
            this.sortCol = col;
            this.sortAsc = asc;
            return this;
        }

        /**
         * 列表
         *
         * @return 列表的结果
         */
        public List<Map<String, Object>> list() {
            List<T> entities = engine.executeNewQuery(where, params, entityClass, 0, 0);
            return groupEntities(entities, groupByCols);
        }

        /**
         * Page
         *
         * @param pn pn
         * @param ps ps
         * @return page的结果
         */
        public Page<Map<String, Object>> page(int pn, int ps) {
            List<T> all = engine.executeNewQuery(where, params, entityClass, 0, 0);
            List<Map<String, Object>> grouped = groupEntities(all, groupByCols);
            int from = (pn - 1) * ps;
            int to = Math.min(from + ps, grouped.size());
            if (from >= grouped.size()) {
                return new Page<>(pn, ps, grouped.size(), Collections.emptyList());
            }
            return new Page<>(pn, ps, grouped.size(), grouped.subList(from, to));
        }

        /**
         * 分组Entities
         *
         * @param entities 实体
         * @param groupByCols 群体bycols
         * @return 群体实体的结果
         */
        private static <T> List<Map<String, Object>> groupEntities(List<T> entities, List<String> groupByCols) {
            if (entities.isEmpty() || groupByCols.isEmpty()) {
                return Collections.emptyList();
            }

            Comparator<List<Object>> listComparator = (a, b) -> {
                int len = Math.min(a.size(), b.size());
                for (int i = 0; i < len; i++) {
                    Comparable ca = toComparable(a.get(i));
                    Comparable cb = toComparable(b.get(i));
                    int cmp = compareNullable(ca, cb);
                    if (cmp != 0) {
                        return cmp;
                    }
                }
                return Integer.compare(a.size(), b.size());
            };

            if (groupByCols.size() == 1) {
                String col = groupByCols.getFirst();
                Map<Object, Long> counts = Wraps.sortedMap();
                for (T entity : entities) {
                    Object val = getFieldValue(entity, col);
                    counts.merge(val, 1L, Long::sum);
                }
                List<Map<String, Object>> result = Wraps.list();
                for (Map.Entry<Object, Long> entry : counts.entrySet()) {
                    Map<String, Object> row = Wraps.linkedMap();
                    row.put(col, entry.getKey());
                    row.put("count", entry.getValue());
                    result.add(row);
                }
                return result;
            }

            Map<List<Object>, Long> counts = Wraps.sortedMap(listComparator);
            for (T entity : entities) {
                List<Object> keys = Wraps.list();
                for (String col : groupByCols) {
                    keys.add(getFieldValue(entity, col));
                }
                counts.merge(keys, 1L, Long::sum);
            }
            List<Map<String, Object>> result = Wraps.list();
            for (Map.Entry<List<Object>, Long> entry : counts.entrySet()) {
                Map<String, Object> row = Wraps.linkedMap();
                List<Object> keys = entry.getKey();
                for (int i = 0; i < groupByCols.size(); i++) {
                    row.put(groupByCols.get(i), keys.get(i));
                }
                row.put("count", entry.getValue());
                result.add(row);
            }
            return result;
        }

        /**
         * 获取字段值
         *
         * @param obj obj
         * @param fieldName 字段名称
         * @return 获取字段值的结果
         */
        private static Object getFieldValue(Object obj, String fieldName) {
            if (obj == null || fieldName == null) {
                return null;
            }
            String getter = "get" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
            for (var method : obj.getClass().getMethods()) {
                if (method.getName().equals(getter) && method.getParameterCount() == 0) {
                    try {
                        return ReflectUtils.invoke(obj, method.getName(), method.getReturnType());
                    } catch (Exception e) {
                        return null;
                    }
                }
            }
            String isGetter = "is" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
            for (var method : obj.getClass().getMethods()) {
                if (method.getName().equals(isGetter) && method.getParameterCount() == 0
                        && (method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class)) {
                    try {
                        return ReflectUtils.invoke(obj, method.getName(), method.getReturnType());
                    } catch (Exception e) {
                        return null;
                    }
                }
            }
            return null;
        }

        /**
         * 转为comparable
         *
         * @param value 值
         * @return 转为comparable的结果
         */
        @SuppressWarnings({"unchecked", "rawtypes"})
        private static Comparable toComparable(Object value) {
            if (value == null) {
                return null;
            }
            if (value instanceof Comparable) {
                return (Comparable) value;
            }
            return value.toString();
        }

        /**
         * 比较Nullable
         *
         * @param a a
         * @param b b
         * @return compare空的结果
         */
        @SuppressWarnings({"unchecked", "rawtypes"})
        private static int compareNullable(Comparable a, Comparable b) {
            if (a == null && b == null) {
                return 0;
            }
            if (a == null) {
                return -1;
            }
            if (b == null) {
                return 1;
            }
            return a.compareTo(b);
        }
    }

    // ==================== executeNewQuery 实现 ====================

    /**
     * 执行基于 WHERE 条件的 Lucene 搜索。
     * <p>
     * 核心流程：
     * <ol>
     *   <li>替换 {@code ?} 占位符为实际参数值</li>
     *   <li>通过 {@link SqlExpressionParser} 解析 SQL WHERE 为 AST（{@link BTreeNode}）</li>
     *   <li>遍历 AST，按字段 Java 类型构建对应的 Lucene {@link Query}</li>
     *   <li>使用 {@link IndexSearcher} 执行搜索</li>
     * </ol>
     * </p>
     *
     * @param where       WHERE 子句（不含 "WHERE" 关键字）
     * @param params      参数值数组
     * @param entityClass 实体类类型
     * @param <T>         实体类型
     * @return 查询结果列表
     */
    @Override
    protected <T> List<T> executeNewQuery(String where, Object[] params, Class<T> entityClass, int limit, int offset) {
        List<T> data = getData(entityClass);
        if (!data.isEmpty()) {
            List<T> filtered;
            if (where == null || where.trim().isEmpty()) {
                filtered = data;
            } else {
                MemoryWhereParser parser = new MemoryWhereParser();
                List<Object> paramList = (params != null)
                        ? Arrays.asList(params)
                        : Collections.emptyList();
                var predicate = parser.parse(where, paramList);
                filtered = data.stream().filter(predicate).toList();
            }
            return sliceByPage(filtered, offset, limit);
        }

        String tableName = getTableName(entityClass);
        Directory directory = indexDirectories.get(tableName);
        if (directory == null || !hasCommittedIndex(directory)) {
            return Collections.emptyList();
        }
        int from = Math.max(offset, 0);
        long need = limit > 0 ? (long) from + limit : DEFAULT_SEARCH_SIZE;
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            int rows = (int) Math.min(need, Math.max(reader.maxDoc(), 1));
            IndexSearcher searcher = new IndexSearcher(reader);
            Query luceneQuery;
            if (where == null || where.trim().isEmpty()) {
                luceneQuery = new MatchAllDocsQuery();
            } else {
                String resolved = resolvePlaceholders(where, params);
                BTreeNode tree = sqlParser.parse(resolved);
                luceneQuery = buildQuery(tree, entityClass);
            }
            TopDocs topDocs = searcher.search(luceneQuery, rows);
            ScoreDoc[] scoreDocs = topDocs.scoreDocs;
            if (from > 0) {
                if (from >= scoreDocs.length) {
                    return Collections.emptyList();
                }
                scoreDocs = Arrays.copyOfRange(scoreDocs, from, scoreDocs.length);
            }
            return documentToEntities(reader, scoreDocs, entityClass);
        } catch (IOException e) {
            throw new RuntimeException("查询失败: " + where, e);
        }
    }

    /**
     * 按 offset/limit 对内存结果做切片，非正值表示不限制。
     *
     * @param data   结果列表
     * @param offset 偏移量
     * @param limit  上限
     * @param <T>    实体类型
     * @return 切片后的列表
     */
    private static <T> List<T> sliceByPage(List<T> data, int offset, int limit) {
        int from = Math.max(offset, 0);
        if (from >= data.size()) {
            return Collections.emptyList();
        }
        int to = limit > 0 ? Math.min(from + limit, data.size()) : data.size();
        return data.subList(from, to);
    }

    /**
     * 替换 SQL 中的 {@code ?} 占位符为实际参数值。
     * <p>字符串值自动加单引号，数值原样输出，null 转为 NULL。</p>
     * @param where where
     * @param params 参数
     * @return resolvePlaceholders的结果
     */
    protected String resolvePlaceholders(String where, Object[] params) {
        if (params == null || params.length == 0) {
            return where;
        }
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        for (int i = 0; i < where.length(); i++) {
            char c = where.charAt(i);
            if (c == '?' && idx < params.length) {
                Object val = params[idx++];
                if (val == null) {
                    sb.append("NULL");
                } else if (val instanceof Number || val instanceof Boolean) {
                    sb.append(val);
                } else {
                    sb.append('\'').append(val.toString().replace("'", "''")).append('\'');
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 将 AST 节点递归转换为 Lucene 查询。
     * @param node 节点
     * @param entityClass 实体类
     * @return 构建查询的结果
     */
    protected Query buildQuery(BTreeNode node, Class<?> entityClass) {
        return switch (node.getType()) {
            case LOGIC -> {
                BooleanQuery.Builder bb = new BooleanQuery.Builder();
                BooleanClause.Occur occur = "AND".equalsIgnoreCase(node.getOperator())
                        ? BooleanClause.Occur.MUST : BooleanClause.Occur.SHOULD;
                bb.add(buildQuery(node.getLeft(), entityClass), occur);
                bb.add(buildQuery(node.getRight(), entityClass), occur);
                yield bb.build();
            }
            case NOT -> {
                BooleanQuery.Builder bb = new BooleanQuery.Builder();
                bb.add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST);
                bb.add(new BooleanClause(buildQuery(node.getRight(), entityClass), BooleanClause.Occur.MUST_NOT));
                yield bb.build();
            }
            case COMPARE -> buildComparison(node, entityClass);
            default -> new MatchAllDocsQuery();
        };
    }

    /**
     * 构建比较节点的 Lucene 查询。
     * @param node 节点
     * @param entityClass 实体类
     * @return 构建comparison的结果
     */
    @SuppressWarnings("unchecked")
    private Query buildComparison(BTreeNode node, Class<?> entityClass) {
        // wrapper 生成的是数据库下划线列名（如 emp_no），索引写入侧用 Java 驼峰字段名（empNo）；
        // 不归一时精确/范围查询恒查无命中（删/改返回 0），读门户因走内存缓存不受影响而掩盖该问题
        String field = resolveIndexField(node.getLeft().asString(), entityClass);
        String op = node.getOperator();

        if ("IS NULL".equalsIgnoreCase(op) || "IS NOT NULL".equalsIgnoreCase(op)) {
            // 字段存在性：任一索引 term 即非 NULL（写入侧对 null 值跳过字段）
            Query exists = new TermRangeQuery(field, null, null, true, true);
            if ("IS NOT NULL".equalsIgnoreCase(op)) {
                return exists;
            }
            return new BooleanQuery.Builder()
                    .add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST)
                    .add(new BooleanClause(exists, BooleanClause.Occur.MUST_NOT))
                    .build();
        }

        if ("IN".equalsIgnoreCase(op) || "NOT IN".equalsIgnoreCase(op)) {
            Object raw = node.getRight().getValue();
            String listStr = raw instanceof String s ? s : String.valueOf(raw);
            List<Object> values = parseInList(listStr);
            BooleanQuery.Builder inner = new BooleanQuery.Builder();
            for (Object v : values) {
                inner.add(exactQuery(field, v, entityClass), BooleanClause.Occur.SHOULD);
            }
            if ("IN".equalsIgnoreCase(op)) {
                return inner.build();
            }
            return new BooleanQuery.Builder()
                    .add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST)
                    .add(new BooleanClause(inner.build(), BooleanClause.Occur.MUST_NOT))
                    .build();
        }

        if ("BETWEEN".equalsIgnoreCase(op)) {
            BTreeNode right = node.getRight();
            Object low = right.getLeft().getValue();
            Object high = right.getRight().getValue();
            return rangeQuery(field, low, high, true, true, entityClass);
        }

        Object value = node.getRight().getValue();

        return switch (op) {
            case "=" -> value == null
                    ? new MatchNoDocsQuery() : exactQuery(field, value, entityClass);
            case "!=" -> {
                if (value == null) {
                    yield new MatchAllDocsQuery();
                }
                BooleanQuery.Builder bb = new BooleanQuery.Builder();
                bb.add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST);
                bb.add(new BooleanClause(exactQuery(field, value, entityClass), BooleanClause.Occur.MUST_NOT));
                yield bb.build();
            }
            case ">" -> rangeQuery(field, value, null, false, false, entityClass);
            case ">=" -> rangeQuery(field, value, null, true, false, entityClass);
            case "<" -> rangeQuery(field, null, value, false, false, entityClass);
            case "<=" -> rangeQuery(field, null, value, false, true, entityClass);
            case "LIKE" -> new WildcardQuery(new Term(field, sqlPatternToWildcard(String.valueOf(value))));
            case "NOT LIKE" -> new BooleanQuery.Builder()
                    .add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST)
                    .add(new BooleanClause(
                            new WildcardQuery(new Term(field, sqlPatternToWildcard(String.valueOf(value)))),
                            BooleanClause.Occur.MUST_NOT))
                    .build();
            default -> throw new UnsupportedOperationException("Lucene 不支持操作符: " + op);
        };
    }

    /**
     * 将 SQL LIKE 模式转为 Lucene 通配符模式：{@code %} → {@code *}，{@code _} → {@code ?}，
     * 模式中的字面量 {@code *}/{@code ?} 以反斜杠转义。
     *
     * @param pattern SQL LIKE 模式
     * @return 通配符模式
     */
    static String sqlPatternToWildcard(String pattern) {
        if (pattern == null) {
            return "\\*";
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : pattern.toCharArray()) {
            switch (ch) {
                case '%':
                    sb.append('*');
                    break;
                case '_':
                    sb.append('?');
                    break;
                default:
                    if (ch == '*' || ch == '?' || ch == '\\') {
                        sb.append('\\');
                    }
                    sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 字段精确匹配查询（=）。
     * <p>根据字段的 Java 类型选择正确的 Lucene Query 子类。</p>
     * @param field 字段
     * @param value 值
     * @param entityClass 实体类
     * @return exact查询的结果
     */
    private Query exactQuery(String field, Object value, Class<?> entityClass) {
        if (value == null) {
            return new MatchNoDocsQuery();
        }
        Class<?> type = resolveFieldType(field, entityClass);
        if (type == null) {
            return new TermQuery(new Term(field, String.valueOf(value)));
        }
        if (type == Integer.class || type == int.class) {
            return IntPoint.newExactQuery(field, asNumber(value, type).intValue());
        }
        if (type == Long.class || type == long.class) {
            return LongPoint.newExactQuery(field, asNumber(value, type).longValue());
        }
        if (type == Float.class || type == float.class) {
            return FloatPoint.newExactQuery(field, asNumber(value, type).floatValue());
        }
        if (type == Double.class || type == double.class) {
            return DoublePoint.newExactQuery(field, asNumber(value, type).doubleValue());
        }
        if (type == Short.class || type == short.class || type == Byte.class || type == byte.class) {
            return IntPoint.newExactQuery(field, asNumber(value, type).intValue());
        }
        if (type == Date.class || type == LocalDateTime.class || type == LocalDate.class) {
            return LongPoint.newExactQuery(field, toEpochMillis(coerce(value, type), type));
        }
        if (type == Boolean.class || type == boolean.class) {
            return new TermQuery(new Term(field, String.valueOf(value)));
        }
        return new TermQuery(new Term(field, String.valueOf(value)));
    }

    /**
     * 将查询值转为字段数值类型（字符串参数经 Converter 归一，避免直接强转 CCE）。
     *
     * @param value 值
     * @param type 类型
     * @return 数值结果
     */
    private static Number asNumber(Object value, Class<?> type) {
        if (value instanceof Number n) {
            return n;
        }
        Object converted = Converter.convertIfNecessary(String.valueOf(value),
                type.isPrimitive() ? wrapped(type) : type);
        if (converted instanceof Number n) {
            return n;
        }
        throw new IllegalArgumentException("Lucene 查询值无法转为数值: field value=" + value
                + ", 目标类型=" + type.getName());
    }

    /**
     * 基本类型到包装类型的映射。
     *
     * @param type 类型
     * @return 包装后的类型
     */
    private static Class<?> wrapped(Class<?> type) {
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        return type;
    }

    /**
     * 将字符串查询值转换为目标日期/时间类型。
     *
     * @param value 值
     * @param type 类型
     * @return 转换后的值
     */
    private static Object coerce(Object value, Class<?> type) {
        if (type.isInstance(value)) {
            return value;
        }
        Object converted = Converter.convertIfNecessary(String.valueOf(value), type);
        if (converted != null && type.isInstance(converted)) {
            return converted;
        }
        return value;
    }

    /**
     * 范围查询（>, >=, <, <=, BETWEEN）。
     */
    private Query rangeQuery(String field, Object low, Object high,
                             boolean lowIncl, boolean highIncl, Class<?> entityClass) {
        Class<?> type = resolveFieldType(field, entityClass);
        if (type == null) {
            return new TermRangeQuery(field,
                    low == null ? null : new BytesRef(String.valueOf(low)),
                    high == null ? null : new BytesRef(String.valueOf(high)),
                    lowIncl, highIncl);
        }

        if (type == Integer.class || type == int.class) {
            int l = low != null ? asNumber(low, type).intValue() : Integer.MIN_VALUE;
            int h = high != null ? asNumber(high, type).intValue() : Integer.MAX_VALUE;
            if (!lowIncl && low != null) {
                l = Math.addExact(l, 1);
            }
            if (!highIncl && high != null) {
                h = Math.addExact(h, -1);
            }
            return IntPoint.newRangeQuery(field, l, h);
        }
        if (type == Long.class || type == long.class) {
            long l = low != null ? asNumber(low, type).longValue() : Long.MIN_VALUE;
            long h = high != null ? asNumber(high, type).longValue() : Long.MAX_VALUE;
            if (!lowIncl && low != null) {
                l = Math.addExact(l, 1);
            }
            if (!highIncl && high != null) {
                h = Math.addExact(h, -1);
            }
            return LongPoint.newRangeQuery(field, l, h);
        }
        if (type == Float.class || type == float.class) {
            float l = low != null ? asNumber(low, type).floatValue() : Float.NEGATIVE_INFINITY;
            float h = high != null ? asNumber(high, type).floatValue() : Float.POSITIVE_INFINITY;
            if (!lowIncl && low != null) {
                l = Math.nextUp(l);
            }
            if (!highIncl && high != null) {
                h = Math.nextDown(h);
            }
            return FloatPoint.newRangeQuery(field, l, h);
        }
        if (type == Double.class || type == double.class) {
            double l = low != null ? asNumber(low, type).doubleValue() : Double.NEGATIVE_INFINITY;
            double h = high != null ? asNumber(high, type).doubleValue() : Double.POSITIVE_INFINITY;
            if (!lowIncl && low != null) {
                l = Math.nextUp(l);
            }
            if (!highIncl && high != null) {
                h = Math.nextDown(h);
            }
            return DoublePoint.newRangeQuery(field, l, h);
        }
        if (type == Short.class || type == short.class || type == Byte.class || type == byte.class) {
            int l = low != null ? asNumber(low, type).intValue() : Integer.MIN_VALUE;
            int h = high != null ? asNumber(high, type).intValue() : Integer.MAX_VALUE;
            if (!lowIncl && low != null) {
                l = Math.addExact(l, 1);
            }
            if (!highIncl && high != null) {
                h = Math.addExact(h, -1);
            }
            return IntPoint.newRangeQuery(field, l, h);
        }
        if (type == Date.class || type == LocalDateTime.class || type == LocalDate.class) {
            long l = low != null ? toEpochMillis(coerce(low, type), type) : Long.MIN_VALUE;
            long h = high != null ? toEpochMillis(coerce(high, type), type) : Long.MAX_VALUE;
            if (!lowIncl && low != null) {
                l = Math.addExact(l, 1);
            }
            if (!highIncl && high != null) {
                h = Math.addExact(h, -1);
            }
            return LongPoint.newRangeQuery(field, l, h);
        }
        return new TermRangeQuery(field,
                low == null ? null : new BytesRef(String.valueOf(low)),
                high == null ? null : new BytesRef(String.valueOf(high)),
                lowIncl, highIncl);
    }

    /**
     * 反射获取实体字段的 Java 类型。
     * @param fieldName 字段名称
     * @param entityClass 实体类
     * @return resolve字段类型的结果
     */
    private Class<?> resolveFieldType(String fieldName, Class<?> entityClass) {
        java.lang.reflect.Field f = ReflectUtils.findField(entityClass, fieldName);
        return f != null ? f.getType() : null;
    }

    /**
     * 把查询列名归一为索引字段名。
     * <p>索引写入用实体 Java 字段名（驼峰，如 {@code empNo}），而 wrapper 生成的
     * {@code where} 用数据库下划线列名（如 {@code emp_no}）。先按原名查实体字段，
     * 查不到再转驼峰查；都查不到时保持原名（全文聚合字段等非实体属性名不受影响）。</p>
     *
     * @param columnName 查询侧列名（可能为下划线风格）
     * @param entityClass 实体类
     * @return 索引字段名
     */
    static String resolveIndexField(String columnName, Class<?> entityClass) {
        if (columnName == null || columnName.isEmpty() || entityClass == null) {
            return columnName;
        }
        if (ReflectUtils.findField(entityClass, columnName) != null) {
            return columnName;
        }
        String camel = toCamelCase(columnName);
        if (!camel.equals(columnName) && ReflectUtils.findField(entityClass, camel) != null) {
            return camel;
        }
        return columnName;
    }

    /**
     * 下划线列名转驼峰属性名（{@code emp_no} → {@code empNo}）。
     *
     * @param columnName 下划线列名
     * @return 驼峰名
     */
    static String toCamelCase(String columnName) {
        StringBuilder sb = new StringBuilder(columnName.length());
        boolean upperNext = false;
        for (int i = 0; i < columnName.length(); i++) {
            char c = columnName.charAt(i);
            if (c == '_') {
                upperNext = true;
            } else if (upperNext) {
                sb.append(Character.toUpperCase(c));
                upperNext = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 解析 入 列表字符串 {@code ('a','b')} 或 {@code (1,2,3)} 为值列表。
     * @param list 列表
     * @return 解析入列表的结果
     */
    private List<Object> parseInList(String list) {
        List<Object> result = Wraps.list();
        String trimmed = list.trim();
        if (trimmed.startsWith("(") && trimmed.endsWith(")")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
            int i = 0;
            while (i < trimmed.length()) {
                char c = trimmed.charAt(i);
                if (c == '\'' || c == '"') {
                    StringBuilder sb = new StringBuilder();
                    i++;
                    boolean closed = false;
                    while (i < trimmed.length()) {
                        char ch = trimmed.charAt(i);
                        if (ch == c) {
                            if (i + 1 < trimmed.length() && trimmed.charAt(i + 1) == c) {
                                sb.append(c);
                                i += 2;
                                continue;
                            }
                            i++;
                            closed = true;
                            break;
                        }
                        sb.append(ch);
                        i++;
                    }
                    result.add(sb.toString());
                    if (!closed) {
                        break;
                    }
                } else if (c == ',') {
                    i++;
                } else if (!Character.isWhitespace(c)) {
                    int end = i;
                    while (end < trimmed.length() && trimmed.charAt(end) != ',' &&
                            !Character.isWhitespace(trimmed.charAt(end))) {
                        end++;
                    }
                    String token = trimmed.substring(i, end).trim();
                    if (!token.isEmpty()) {
                        result.add(parseNumericOrString(token));
                    }
                    i = end;
                } else {
                    i++;
                }
            }
        }
        return result;
    }

    /**
     * 将 IN 列表中的裸标记依次尝试按 长整型、双精度、原始字符串解析。
     *
     * @param token 标记文本
     * @return 解析出的值
     */
    private static Object parseNumericOrString(String token) {
        if ("NULL".equalsIgnoreCase(token)) {
            return null;
        }
        try {
            return Long.parseLong(token);
        } catch (NumberFormatException ignored) {
            // 继续尝试浮点
        }
        try {
            return Double.parseDouble(token);
        } catch (NumberFormatException ignored) {
            // 继续按字符串处理
        }
        return token;
    }

    /**
     * 将日期/时间值转换为毫秒时间戳。
     * @param value 值
     * @param type 类型
     * @return 转为轮次millis的结果
     */
    private static long toEpochMillis(Object value, Class<?> type) {
        if (type == Date.class) {
            return ((Date) value).getTime();
        }
        if (type == LocalDateTime.class) {
            return ((LocalDateTime) value).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        }
        if (type == LocalDate.class) {
            return ((LocalDate) value).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
        }
        return ((Number) value).longValue();
    }

    /**
     * 获取指定实体类对应的数据列表。
     * <p>
     * 优先从内存 数据存储 返回通过 存储() 注入的数据；
     * 若 数据存储 为空，则返回空列表（数据通过 索引() 进入 Lucene 索引）。
     * </p>
     *
     * @param entityClass 实体类类型
     * @param <T>         实体类型
     * @return 数据列表
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> getData(Class<T> entityClass) {
        return super.getData(entityClass);
    }

    /**
     * 将实体类名称转换为表名。
     * <p>
     * 转换规则：驼峰命名转下划线命名。
     * 例如：{@code UserInfo} → {@code user_info}，{@code User} → {@code user}。
     * </p>
     *
     * @param entityClass 实体类
     * @param <T>         实体类型
     * @return 表名
     */
    @Override
    public <T> String getTableName(Class<T> entityClass) {
        var simpleName = entityClass.getSimpleName();
        var sb = new StringBuilder();
        for (char c : simpleName.toCharArray()) {
            if (Character.isUpperCase(c) && !sb.isEmpty()) {
                sb.append('_');
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    // ==================== 内部方法 ====================

    /**
     * 获取或创建指定表名的索引目录。
     *
     * @param tableName 表名
     * @return Directory 实例
     */
    Directory getOrCreateDirectory(String tableName) {
        return indexDirectories.computeIfAbsent(tableName, name -> {
            try {
                return indexPath != null
                        ? FSDirectory.open(indexPath.resolve(name))
                        : new org.apache.lucene.store.ByteBuffersDirectory();
            } catch (IOException e) {
                throw new RuntimeException("创建索引目录失败: " + name, e);
            }
        });
    }

    /**
     * 取或创建索引目录（对外入口，供搜索引擎门户使用）。
     *
     * @param tableName 表名
     * @return 索引目录
     */
    public Directory ensureIndexDirectory(String tableName) {
        return getOrCreateDirectory(tableName);
    }

    /**
     * 判断索引目录内是否存在已提交索引段（对外入口，供搜索引擎门户使用）。
     *
     * @param directory 索引目录
     * @return 有已提交段返回 {@code true}
     */
    public boolean hasCommittedSegments(Directory directory) {
        return directory != null && hasCommittedIndex(directory);
    }

    // ==================== 元数据门户支持（SearchEngine 实现使用） ====================

    /**
     * 索引根目录；{@code null} 表示内存目录（不落盘）。
     *
     * @return 索引根目录或 {@code null}
     */
    public Path getIndexPath() {
        return indexPath;
    }

    /**
     * 当前已打开索引的表名集合（不含仅存在于磁盘、尚未打开的目录）。
     *
     * @return 表名集合（按名字排序）
     */
    public java.util.Set<String> listIndexNames() {
        java.util.Set<String> names = new java.util.TreeSet<>(indexDirectories.keySet());
        return names;
    }

    /**
     * 取已打开的索引目录（不创建）。
     *
     * @param tableName 表名
     * @return 目录；未打开返回 {@code null}
     */
    public Directory getIndexDirectory(String tableName) {
        return indexDirectories.get(tableName);
    }

    /**
     * 关闭并移除指定表名的索引目录，同时丢弃其已声明字段。
     *
     * @param tableName 表名
     * @return 原来存在目录并已关闭返回 {@code true}；不存在返回 {@code false}
     */
    public boolean removeIndex(String tableName) {
        declaredFields.remove(tableName);
        Directory directory = indexDirectories.remove(tableName);
        if (directory == null) {
            return false;
        }
        try {
            directory.close();
        } catch (IOException e) {
            log.warn("关闭 Lucene 索引目录失败: {}", tableName, e);
        }
        return true;
    }

    /**
     * 登记索引的声明字段类型（Lucene 自身不保存字段类型，由门户侧记忆）。
     *
     * @param tableName 表名
     * @param types     字段名 → 类型
     */
    public void registerDeclaredFields(String tableName, java.util.Map<String, String> types) {
        if (types == null || types.isEmpty()) {
            return;
        }
        declaredFields.computeIfAbsent(tableName,
                k -> java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>())).putAll(types);
    }

    /**
     * 取索引的声明字段类型。
     *
     * @param tableName 表名
     * @return 字段名 → 类型；未声明返回空映射
     */
    public java.util.Map<String, String> getDeclaredFields(String tableName) {
        java.util.Map<String, String> types = declaredFields.get(tableName);
        return types == null ? java.util.Map.of() : types;
    }

    /**
     * 判断目录内是否存在已提交索引段。
     * <p>内存目录（{@code ByteBuffersDirectory}）或新建文件目录在写入提交前没有任何
     * {@code segments*} 文件，此时 {@code DirectoryReader.open} 会抛
     * {@link IndexNotFoundException}；这类「空索引」在读路径上等价于无数据，
     * 在删/改路径上等价于无命中，应返回空而不是把未提交状态暴露成异常。</p>
     *
     * @param directory 索引目录
     * @return 有已提交段返回 true；目录为空（无 {@code segments*}）返回 false
     */
    static boolean hasCommittedIndex(Directory directory) {
        try {
            for (String name : directory.listAll()) {
                if (name.startsWith("segments")) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 执行更新
    */
    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        if (sql == null || !sql.hasSet() || !sql.hasWhere()) {
            return 0;
        }

        String setClause = sql.setClause();
        List<Object> params = sql.params();
        Map<String, Object> setValues = Wraps.linkedMap();
        java.util.regex.Matcher m = SET_ASSIGNMENT.matcher(setClause);
        int paramIdx = 0;
        while (m.find()) {
            if (paramIdx >= params.size()) {
                throw new IllegalStateException("SET 子句占位符数量超过参数数量");
            }
            String col = m.group(1);
            if (!SqlName.isSimple(col)) {
                throw new IllegalArgumentException("非法字段名: " + col);
            }
            setValues.put(col, params.get(paramIdx++));
        }
        if (setValues.isEmpty()) {
            throw new IllegalArgumentException("SET 子句无法解析: " + setClause);
        }

        Object[] whereParams = paramIdx < params.size()
                ? params.subList(paramIdx, params.size()).toArray(new Object[0])
                : new Object[0];

        String whereClause = sql.whereClause();
        Class<T> entityClass = sql.entityClass();

        try {
            List<Document> matchedDocs = searchDocuments(whereClause, whereParams, entityClass);
            if (matchedDocs.isEmpty()) {
                return 0;
            }

            String tableName = getTableName(entityClass);
            Directory directory = getOrCreateDirectory(tableName);
            int updated = 0;
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                for (Document oldDoc : matchedDocs) {
                    String id = oldDoc.get(LuceneFields.ID);
                    if (id == null) {
                        continue;
                    }

                    // 存储字段副本丢失索引形态：先还原实体，应用 SET 后整体重建索引文档
                    T entity = EntityDocumentConverter.toEntity(oldDoc, entityClass);
                    if (entity == null) {
                        continue;
                    }
                    for (Map.Entry<String, Object> entry : setValues.entrySet()) {
                        applySetValue(entity, entry.getKey(), entry.getValue());
                    }

                    writer.updateDocument(new Term(LuceneFields.ID, id),
                            EntityDocumentConverter.toDocument(entity));
                    updated++;
                }
                writer.commit();
            }

            super.executeUpdate(sql);
            return updated;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("[lucene-engine] 更新失败: " + e.getMessage(), e);
        }
    }

    /**
     * 将 SET 值写入实体字段，必要时按字段类型转换。
     *
     * @param entity    实体对象
     * @param fieldName 字段名
     * @param value     新值
     * @param <T>       实体类型
     */
    private <T> void applySetValue(T entity, String fieldName, Object value) {
        java.lang.reflect.Field f = ReflectUtils.findField(entity.getClass(), fieldName);
        if (f == null) {
            throw new IllegalArgumentException("未知字段: " + fieldName);
        }
        Object converted = value == null || f.getType().isInstance(value)
                ? value
                : Converter.convertIfNecessary(value, f.getType());
        ReflectUtils.setField(entity, fieldName, converted);
    }

    /**
     * 执行删除
    */
    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        if (sql == null || !sql.hasWhere()) {
            return 0;
        }

        String whereClause = sql.whereClause();
        List<Object> params = sql.params();
        Object[] whereParams = params.toArray(new Object[0]);
        Class<T> entityClass = sql.entityClass();

        try {
            List<Document> matchedDocs = searchDocuments(whereClause, whereParams, entityClass);
            int count = matchedDocs.size();
            if (count == 0) {
                return 0;
            }

            String tableName = getTableName(entityClass);
            Directory directory = getOrCreateDirectory(tableName);
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                writer.deleteDocuments(buildQueryFromWhere(whereClause, whereParams, entityClass));
                writer.commit();
            }

            super.executeDelete(sql);
            return count;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("[lucene-engine] 删除失败: " + e.getMessage(), e);
        }
    }

    /**
     * 构建查询从where
     *
     * @param where where
     * @param params 参数
     * @param entityClass 实体类
     * @return 构建查询从where的结果
     */
    protected <T> Query buildQueryFromWhere(String where, Object[] params, Class<T> entityClass) {
        if (where == null || where.trim().isEmpty()) {
            return new MatchAllDocsQuery();
        }
        String resolved = resolvePlaceholders(where, params);
        BTreeNode tree = sqlParser.parse(resolved);
        return buildQuery(tree, entityClass);
    }

    /**
     * 搜索文档
     *
     * @param where where
     * @param params 参数
     * @param entityClass 实体类
     * @return 搜索文档的结果
     */
    private <T> List<Document> searchDocuments(String where, Object[] params, Class<T> entityClass) throws IOException {
        Query query = buildQueryFromWhere(where, params, entityClass);
        Directory directory = getOrCreateDirectory(getTableName(entityClass));
        if (!hasCommittedIndex(directory)) {
            // 未提交任何文档（含从未写入、刚建空目录两种情形）：删/改均无命中，
            // 与「索引存在但查无此行」同口径返回空，不把空目录状态升级成异常
            return Collections.emptyList();
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            TopDocs topDocs = searcher.search(query, 10000);
            List<Document> docs = Wraps.list();
            for (ScoreDoc sd : topDocs.scoreDocs) {
                docs.add(reader.document(sd.doc));
            }
            return docs;
        }
    }

    /**
     * 添加字段转为doc
     *
     * @param doc doc
     * @param fieldName 字段名称
     * @param value 值
     */
    static void addFieldToDoc(Document doc, String fieldName, Object value) {
        EntityDocumentConverter.addFieldToDocument(doc, fieldName, value);
    }

    /**
     * 将 Lucene scoredoc 数组转换为实体对象列表。
     * <p>
     * 通过 文档.标识 查找原始实体对象（从 数据存储 缓存）。
     * </p>
     *
     * @param reader      Lucene 目录读取
     * @param scoreDocs   搜索结果
     * @param entityClass 实体类类型
     * @param <T>         实体类型
     * @return 实体对象列表
     */
    @SuppressWarnings("unchecked")
    private <T> List<T> documentToEntities(DirectoryReader reader, ScoreDoc[] scoreDocs, Class<T> entityClass) {
        List<T> results = Wraps.list(scoreDocs.length);
        for (ScoreDoc sd : scoreDocs) {
            try {
                Document doc = reader.document(sd.doc);
                T entity = EntityDocumentConverter.toEntity(doc, entityClass);
                if (entity != null) {
                    results.add(entity);
                } else {
                    // 命中却还原不出实体说明 实体类型 与 索引字段 不匹配，
                    // 静默丢弃会让检索结果少一条而调用方毫无察觉，故显式告警。
                    log.warn("[lucene] 命中文档无法还原为实体，已跳过: entityClass={}", entityClass.getName());
                }
            } catch (IOException e) {
                throw new RuntimeException("读取索引文档失败", e);
            }
        }
        return results;
    }
}
