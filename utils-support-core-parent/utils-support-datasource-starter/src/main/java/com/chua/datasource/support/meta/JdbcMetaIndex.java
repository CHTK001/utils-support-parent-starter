package com.chua.datasource.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.meta.IndexMetadata;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.IndexCreateBuilder;
import com.chua.common.support.utils.StringUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通用 JDBC 索引元数据操作，读取走 {@link DatabaseMetaData}、写入走标准 DDL。
 *
 * <p><b>为什么需要</b>：H2 / SQLite / DuckDB 都有索引能力，但此前各自
 * {@code meta().index()} 直接抛「暂不支持」，把能力缺口伪装成产品不支持。
 * 本类用标准 JDBC 元数据（{@code getIndexInfo}）读、用 {@code CREATE INDEX} /
 * {@code DROP INDEX} 标准语法写，三家共用一份实现。</p>
 *
 * <p><b>与 MySQL 专用实现的差别</b>：{@code MysqlMetaIndex} 读的是
 * {@code INFORMATION_SCHEMA.STATISTICS}（能拿到索引类型、可见性、注释），
 * 本类只承诺 JDBC 标准暴露的信息：索引名、列（按 {@code ORDINAL_POSITION} 排序）、
 * 唯一性、是否主键相关。索引类型与注释在标准元数据里没有可移植来源，
 * 因此保持 {@code null} 而不是猜测。</p>
 *
 * <p><b>写入边界</b>：{@code column(String...)} 会校验标识符（{@link SqlName#checkSimple}），
 * 索引名与表名同样经校验后拼接——标准 JDBC 没有任何方式把标识符作为绑定参数。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class JdbcMetaIndex extends AbstractMetaIndex {

    /**
     * 构造方法（无索引名上下文）。
     *
     * @param metaData 元数据入口
     * @param engine   引擎实例
     */
    public JdbcMetaIndex(AbstractMetaData metaData, Engine engine) {
        super(metaData, engine);
    }

    /**
     * 构造方法（带索引名上下文）。
     *
     * @param metaData  元数据入口
     * @param engine    引擎实例
     * @param indexName 索引名
     */
    public JdbcMetaIndex(AbstractMetaData metaData, Engine engine, String indexName) {
        super(metaData, engine, indexName);
    }

    /**
     * 列出当前表的所有索引。
     *
     * @return 索引定义列表（按索引名、列序排列）
     * @throws IllegalStateException 未指定表名或读取失败
     */
    @Override
    public List<IndexMetadata> list() {
        return readIndexes(null);
    }

    /**
     * 获取指定索引的定义。
     *
     * @param indexName 索引名，{@code null} 时使用构造期上下文
     * @return 索引定义；不存在时返回 {@code null}
     * @throws IllegalStateException 未指定表名或索引名、读取失败
     */
    @Override
    public IndexMetadata get(String indexName) {
        String target = indexName != null ? indexName : this.indexName;
        if (target == null) {
            throw new IllegalStateException("未指定索引名");
        }
        for (IndexMetadata meta : readIndexes(target)) {
            if (target.equals(meta.getName())) {
                return meta;
            }
        }
        return null;
    }

    @Override
    public IndexCreateBuilder create(String indexName) {
        return new JdbcIndexCreateBuilder(this, indexName);
    }

    /**
     * 删除索引。
     *
     * <p>SQLite 与 H2 都接受 {@code DROP INDEX [IF EXISTS] <name>}；DuckDB 同。
     * 索引名不限定表名，因此不需要 {@code onTable}——但这里仍要求先
     * {@code onTable} 以便与其它数据库实现保持一致的调用习惯。</p>
     *
     * @param indexName 索引名
     * @return true 表示执行成功
     * @throws IllegalStateException 未指定表名或执行失败
     */
    @Override
    public boolean drop(String indexName) {
        if (tableName == null) {
            throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
        }
        String sql = "DROP INDEX IF EXISTS " + quote(SqlName.checkSimple(indexName, "索引名"));
        return execute(sql);
    }

    /**
     * 读取索引定义。
     *
     * <p>{@code getIndexInfo} 对每个索引列返回一行，这里按索引名归并成一条定义，
     * 列序取 {@code ORDINAL_POSITION}——不排序会让复合索引的列顺序随机。</p>
     *
     * @param indexName 索引名过滤，{@code null} 表示全部
     * @return 索引定义列表
     * @throws IllegalStateException 未指定表名或读取失败
     */
    private List<IndexMetadata> readIndexes(String indexName) {
        if (tableName == null) {
            throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
        }
        String safeTable = SqlName.checkSimple(tableName, "表名");
        Map<String, IndexMetadata> byName = new LinkedHashMap<>();
        Map<String, Map<Integer, String>> columnsByIndex = new LinkedHashMap<>();
        try (Connection conn = getConnection()) {
            DatabaseMetaData dbmd = conn.getMetaData();
            String catalog = conn.getCatalog();
            String schema = conn.getSchema();
            try (ResultSet rs = dbmd.getIndexInfo(catalog, schema, safeTable, false, true)) {
                while (rs.next()) {
                    // TABLE_STATISTIC 行没有索引名，必须跳过，否则会造出空名索引
                    String name = rs.getString("INDEX_NAME");
                    if (StringUtils.isEmpty(name)) {
                        continue;
                    }
                    if (indexName != null && !indexName.equals(name)) {
                        continue;
                    }
                    IndexMetadata meta = byName.computeIfAbsent(name, key -> {
                        IndexMetadata created = new IndexMetadata();
                        created.setName(key);
                        created.setTableName(safeTable);
                        return created;
                    });
                    try {
                        // NON_UNIQUE 在多数驱动里恒可用；个别驱动返回布尔，个别返回数字
                        Object nonUnique = rs.getObject("NON_UNIQUE");
                        meta.setUnique(!isTruthy(nonUnique));
                    } catch (SQLException ignored) {
                        // 驱动未提供该列时保持默认（false），不据此判定唯一
                    }
                    String column = rs.getString("COLUMN_NAME");
                    if (StringUtils.isNotEmpty(column)) {
                        int position = rs.getInt("ORDINAL_POSITION");
                        columnsByIndex.computeIfAbsent(name, key -> new java.util.TreeMap<>())
                                .put(position, column);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("读取索引失败: " + safeTable, e);
        }
        List<IndexMetadata> result = Wraps.list(byName.size());
        byName.forEach((name, meta) -> {
            Map<Integer, String> columns = columnsByIndex.get(name);
            List<String> ordered = Wraps.list(columns == null ? 0 : columns.size());
            if (columns != null) {
                ordered.addAll(columns.values());
            }
            meta.setColumns(ordered);
            if (ordered.size() == 1) {
                meta.setColumnName(ordered.getFirst());
            }
            result.add(meta);
        });
        return result;
    }

    /**
     * 判断驱动返回的布尔值语义。
     *
     * <p>不同驱动对 {@code NON_UNIQUE} 的返回类型不一致（{@link Boolean} /
     * {@link Number} / 字符串），这里统一收敛，避免 {@code getBoolean} 在
     * 非标准驱动上抛异常。</p>
     *
     * @param value 原始值
     * @return true 表示非 0 / 非 false
     */
    private static boolean isTruthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() != 0;
        }
        return Boolean.parseBoolean(String.valueOf(value).trim());
    }

    /**
     * 执行一条 DDL。
     *
     * @param sql 语句
     * @return true 表示执行成功
     * @throws IllegalStateException 执行失败
     */
    private boolean execute(String sql) {
        try (Connection conn = getConnection();
             Statement statement = conn.createStatement()) {
            statement.execute(sql);
            return true;
        } catch (Exception e) {
            throw new IllegalStateException("执行索引 DDL 失败: " + sql, e);
        }
    }

    /**
     * 引用标识符（使用方言引用符，方言缺失时原样返回）。
     *
     * @param name 标识符
     * @return 引用后的标识符
     */
    private String quote(String name) {
        Dialect dialect = resolveDialect();
        return dialect != null ? dialect.quote(name) : name;
    }

    /**
     * 解析当前默认数据源的方言。
     *
     * @return 方言实例；数据源或方言缺失时返回 null
     */
    private Dialect resolveDialect() {
        String name = engine.getDefaultDataSourceName();
        if (name == null) {
            return null;
        }
        EngineDataSource<?> eds = engine.getDataSource(name);
        return eds != null ? eds.getDialect() : null;
    }

    /**
     * 获取默认数据源的 JDBC 连接。
     *
     * @return 连接
     * @throws SQLException 获取失败
     */
    private Connection getConnection() throws SQLException {
        EngineDataSource<?> eds = engine.getDataSource(engine.getDefaultDataSourceName());
        if (eds == null) {
            throw new IllegalStateException("默认数据源未配置");
        }
        Object source = eds.getSource();
        if (source instanceof DataSource dataSource) {
            return dataSource.getConnection();
        }
        throw new IllegalStateException("数据源类型不支持 JDBC 连接获取");
    }

    /**
     * 通用建索引链式构建器，生成标准 {@code CREATE [UNIQUE] INDEX} 语句。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class JdbcIndexCreateBuilder implements IndexCreateBuilder {

        /**
         * 所属索引元数据入口
         */
        private final JdbcMetaIndex metaIndex;

        /**
         * 索引名
         */
        private final String indexName;

        /**
         * 索引列（按添加顺序）
         */
        private final List<String> columns = Wraps.list();

        /**
         * 是否唯一索引
         */
        private boolean unique;

        /**
         * 索引类型（部分库如 DuckDB 支持 ART 等，标准语法下作为 {@code USING} 子句）
         */
        private String type;

        /**
         * 构造构建器。
         *
         * @param metaIndex 所属索引元数据入口
         * @param indexName 索引名
         */
        JdbcIndexCreateBuilder(JdbcMetaIndex metaIndex, String indexName) {
            this.metaIndex = metaIndex;
            this.indexName = indexName;
        }

        @Override
        public IndexCreateBuilder column(String columnName) {
            columns.add(columnName);
            return this;
        }

        @Override
        public IndexCreateBuilder columns(String... columnNames) {
            if (columnNames != null) {
                for (String column : columnNames) {
                    columns.add(column);
                }
            }
            return this;
        }

        @Override
        public IndexCreateBuilder unique() {
            this.unique = true;
            return this;
        }

        @Override
        public IndexCreateBuilder type(String type) {
            this.type = type;
            return this;
        }

        @Override
        public IndexCreateBuilder using(String algorithm) {
            this.type = algorithm;
            return this;
        }

        @Override
        public IndexCreateBuilder comment(String comment) {
            // 标准 CREATE INDEX 没有注释子句；H2 / SQLite / DuckDB 均不支持，显式拒绝而不是静默丢弃
            throw new UnsupportedOperationException("当前数据库的标准 CREATE INDEX 不支持索引注释");
        }

        @Override
        public IndexCreateBuilder visible(boolean visible) {
            throw new UnsupportedOperationException("当前数据库的标准 CREATE INDEX 不支持索引可见性");
        }

        /**
         * 执行建索引语句，并以字典读回结果作为返回值。
         *
         * @return 落库后的索引定义；驱动不支持读回时返回不完整定义而非 null
         * @throws IllegalStateException 未指定表名、列为空或执行失败
         */
        @Override
        public IndexMetadata execute() {
            if (metaIndex.tableName == null) {
                throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
            }
            if (columns.isEmpty()) {
                throw new IllegalStateException("索引列不能为空");
            }
            String safeIndex = SqlName.checkSimple(indexName, "索引名");
            String safeTable = SqlName.checkSimple(metaIndex.tableName, "表名");
            StringBuilder sql = new StringBuilder("CREATE ");
            if (unique) {
                sql.append("UNIQUE ");
            }
            sql.append("INDEX ").append(metaIndex.quote(safeIndex));
            sql.append(" ON ").append(metaIndex.quote(safeTable)).append(" (");
            List<String> quoted = Wraps.list(columns.size());
            for (String column : columns) {
                quoted.add(metaIndex.quote(SqlName.checkSimple(column, "列名")));
            }
            sql.append(String.join(", ", quoted)).append(')');
            if (StringUtils.isNotEmpty(type)) {
                sql.append(" USING ").append(SqlName.checkSimple(type, "索引类型"));
            }
            metaIndex.execute(sql.toString());
            IndexMetadata created = metaIndex.get(safeIndex);
            if (created != null) {
                return created;
            }
            // 驱动不回填字典时返回已确认的意图，避免调用方拿到 null 误判失败
            IndexMetadata fallback = new IndexMetadata();
            fallback.setName(safeIndex);
            fallback.setTableName(safeTable);
            fallback.setColumns(List.copyOf(columns));
            fallback.setUnique(unique);
            return fallback;
        }
    }
}
