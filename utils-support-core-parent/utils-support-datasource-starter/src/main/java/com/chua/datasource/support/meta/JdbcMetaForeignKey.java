package com.chua.datasource.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.ForeignKeyCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.ForeignKeyDef;
import com.chua.common.support.utils.StringUtils;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 通用 JDBC 外键实现（{@link DatabaseMetaData#getImportedKeys} + 标准 {@code ALTER TABLE ... ADD/DROP CONSTRAINT}）。
 *
 * <p><b>能覆盖谁</b>：只要驱动正确实现 {@code getImportedKeys}，本实现即可用。当前接入的
 * 是 H2 / SQLite / DuckDB 三套嵌入式库，它们都完整支持该接口与
 * {@code ALTER TABLE ... ADD CONSTRAINT ... FOREIGN KEY} 语法。方言差异只在标识符引用
 * 与是否支持 {@code DROP CONSTRAINT}（SQLite 不支持，见 {@link #drop(String)}）。</p>
 *
 * <p><b>复合外键的表达</b>：{@link ForeignKeyDef} 是<b>单列</b>模型（没有 {@code ORDINAL_POSITION}
 * 字段），因此这里把复合外键按 {@code KEY_SEQ} 顺序<strong>展开成多条定义</strong>，同一约束名会
 * 出现多次，每条的 {@code columnName}/{@code refColumnName} 是一对。这与
 * {@code PostgresqlMetaForeignKey} 的既定口径一致——不另造第二套表达。</p>
 *
 * <p><b>大小写口径（本实现最容易踩的地方）</b>：{@code JdbcMetaTable} 用方言引用符建表
 * （H2 的双引号内<strong>保留原大小写</strong>），所以实际存储的表名/列名可能与调用方传入的字面量
 * 不同。{@code getImportedKeys} 的 {@code table} 参数是<b>大小写敏感的模式匹配</b>，传错就静默返回空。
 * 这里按 {@code ORDINAL_POSITION}/{@code KEY_SEQ} 的值原样回填，让 {@link ForeignKeyDef}
 * 反映<strong>库里真实的名字</strong>而不是调用方输入的写法。</p>
 *
 * <p><b>能力边界</b>：</p>
 * <ul>
 *   <li>{@code onDelete/onUpdate} 从驱动的 {@code DELETE_RULE}/{@code UPDATE_RULE} 读；
 *       驱动普遍返回 {@code importedKeyCascade} 等数字，这里翻译成 SQL 标准关键字。</li>
 *   <li>SQLite 不支持 {@code ALTER TABLE ... DROP CONSTRAINT}（只能重建表），因此
 *       {@link #drop(String)} 在 SQLite 上显式抛 {@link UnsupportedOperationException}，
 *       不生成一条必然失败的 SQL。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class JdbcMetaForeignKey extends AbstractMetaForeignKey {

    /**
     * 外键名上下文（来自 {@code MetaData#fk(String)}）。
     *
     * <p>{@code MetaData#fk(String)} 传的是<strong>外键名</strong>，而基类第三参语义是
     * <strong>表名</strong>。两者混放会让 {@code list()} 被外键名当成表名过滤成空结果，
     * 因此单独存一份。</p>
     */
    private String fkNameContext;

    /**
     * 构造（无表名上下文）。
     *
     * @param metaData 元数据入口
     * @param engine   引擎实例
     */
    public JdbcMetaForeignKey(AbstractMetaData metaData, Engine engine) {
        super(metaData, engine);
    }

    /**
     * 构造（带表名上下文）。
     *
     * @param metaData  元数据入口
     * @param engine    引擎实例
     * @param tableName 表名
     */
    public JdbcMetaForeignKey(AbstractMetaData metaData, Engine engine, String tableName) {
        super(metaData, engine, tableName);
    }

    /**
     * 构造（带外键名上下文，对应 {@code MetaData#fk(String)}）。
     *
     * @param metaData 元数据入口
     * @param engine   引擎实例
     * @param fkName   外键名
     * @param byName   固定传 {@code true}，仅用于与表名构造器区分（Java 无法只靠参数名重载）
     */
    public JdbcMetaForeignKey(AbstractMetaData metaData, Engine engine, String fkName, boolean byName) {
        super(metaData, engine);
        if (byName) {
            this.fkNameContext = fkName;
        } else {
            this.tableName = fkName;
        }
    }

    /**
     * 列出当前表的外键。
     *
     * @return 外键定义列表；复合外键按列序展开为多条
     * @throws IllegalStateException 未指定表名
     */
    @Override
    public List<ForeignKeyDef> list() {
        return read(fkNameContext);
    }

    /**
     * 取指定外键名。
     *
     * @param fkName 外键名称
     * @return 第一条匹配的外键定义；不存在返回 {@code null}
     */
    @Override
    public ForeignKeyDef get(String fkName) {
        List<ForeignKeyDef> matched = read(fkName);
        return matched.isEmpty() ? null : matched.get(0);
    }

    /**
     * 添加外键。
     *
     * <p><b>SQLite / DuckDB 会在这里直接拒绝</b>：两者的外键只能在
     * {@code CREATE TABLE} 时内联声明，{@code ALTER TABLE ... ADD CONSTRAINT} 不被支持。
     * 提前抛异常能直接告诉调用方「改成建表时声明」，比让驱动回一条语法错误的指导价值高。</p>
     *
     * @param fkName 外键名称
     * @return 创建构建器
     * @throws UnsupportedOperationException 当前库不支持 ALTER 加约束
     */
    @Override
    public ForeignKeyCreateBuilder add(String fkName) {
        if (!supportsAlterConstraint()) {
            throw new UnsupportedOperationException(
                    databaseProduct() + " 不支持 ALTER TABLE ... ADD CONSTRAINT："
                            + "外键必须在 CREATE TABLE 时内联声明（CONSTRAINT <name> FOREIGN KEY ... REFERENCES ...）");
        }
        return new CreateBuilder(fkName);
    }

    /**
     * 删除外键。
     *
     * <p>SQLite 没有 {@code ALTER TABLE ... DROP CONSTRAINT}（要重建整表），因此在这里
     * 显式抛异常并说明原因——生成一条必然失败的 SQL 只会让调用方拿到一个无信息量的语法错误。</p>
     *
     * @param fkName 外键名称
     * @return true 表示已执行删除
     * @throws UnsupportedOperationException SQLite
     * @throws IllegalStateException         未指定表名或执行失败
     */
    @Override
    public boolean drop(String fkName) {
        if (tableName == null) {
            throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
        }
        String safeFk = SqlName.checkSimple(fkName, "外键名");
        if (!supportsAlterConstraint()) {
            throw new UnsupportedOperationException(
                    databaseProduct() + " 不支持 ALTER TABLE ... DROP CONSTRAINT："
                            + "删除外键需要重建表（保留数据后重新 CREATE TABLE，且不再声明该外键）");
        }
        String sql = "ALTER TABLE " + quote(tableName) + " DROP CONSTRAINT " + quote(safeFk);
        runDdl(sql, "删除外键 " + safeFk);
        return true;
    }

    // ==================== 读路径 ====================

    /**
     * 读外键（{@code getImportedKeys} 每列一行，按约束名归并、按列序排序）。
     *
     * @param fkName 只保留该外键名的行；{@code null} 表示全部
     * @return 外键定义列表
     */
    private List<ForeignKeyDef> read(String fkName) {
        if (tableName == null) {
            if (fkName == null) {
                throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
            }
            // 只按外键名查时不需要表名：遍历当前 schema 的全部表再按名过滤
            return readByConstraintName(fkName);
        }
        String safeTable = SqlName.checkSimple(tableName, "表名");
        // 先按约束名聚合，再按 KEY_SEQ 排序，保证复合外键的列序稳定
        Map<String, TreeMap<Integer, ForeignKeyDef>> grouped = new LinkedHashMap<>();
        try (Connection conn = getConnection()) {
            DatabaseMetaData dbmd = conn.getMetaData();
            collectImportedKeys(dbmd, conn.getCatalog(), conn.getSchema(), safeTable, fkName, grouped);
        } catch (SQLException e) {
            throw new IllegalStateException("读取外键失败（表 " + safeTable + "）", e);
        }
        List<ForeignKeyDef> result = Wraps.list();
        grouped.values().forEach(bySeq -> result.addAll(bySeq.values()));
        return result;
    }

    /**
     * 只按外键名查（不要求先指定表）。
     *
     * <p>标准 JDBC 没有「按外键名查」的入口，因此遍历当前 schema 的全部表逐个
     * {@code getImportedKeys}。表数量很大时这是 O(表数) 的往返，属已知代价——
     * 常规用法是先 {@code onTable} 再 {@code get(name)}。</p>
     *
     * @param fkName 外键名
     * @return 匹配到的外键定义
     */
    private List<ForeignKeyDef> readByConstraintName(String fkName) {
        String safeFk = SqlName.checkSimple(fkName, "外键名");
        Map<String, TreeMap<Integer, ForeignKeyDef>> grouped = new LinkedHashMap<>();
        try (Connection conn = getConnection()) {
            DatabaseMetaData dbmd = conn.getMetaData();
            String catalog = conn.getCatalog();
            String schema = conn.getSchema();
            List<String> tables = Wraps.list();
            try (ResultSet rs = dbmd.getTables(catalog, schema, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    tables.add(rs.getString("TABLE_NAME"));
                }
            }
            for (String table : tables) {
                collectImportedKeys(dbmd, catalog, schema, table, safeFk, grouped);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("按名读取外键失败: " + safeFk, e);
        }
        List<ForeignKeyDef> result = Wraps.list();
        grouped.values().forEach(bySeq -> result.addAll(bySeq.values()));
        return result;
    }

    /**
     * 收集一张表的导入外键。
     *
     * @param dbmd    元数据入口
     * @param catalog 目录
     * @param schema  模式
     * @param table   表名
     * @param fkName  外键名过滤（{@code null} 表示不过滤）
     * @param grouped 结果容器（约束名 → 列序 → 定义）
     * @throws SQLException 驱动读取失败
     */
    private static void collectImportedKeys(DatabaseMetaData dbmd, String catalog, String schema, String table,
                                            String fkName,
                                            Map<String, TreeMap<Integer, ForeignKeyDef>> grouped)
            throws SQLException {
        try (ResultSet rs = dbmd.getImportedKeys(catalog, schema, table)) {
            while (rs.next()) {
                String name = rs.getString("FK_NAME");
                if (StringUtils.isEmpty(name)) {
                    // 匿名外键：驱动给不出名字，无法按名索引，跳过（不编造一个假名字）
                    continue;
                }
                if (fkName != null && !fkName.equals(name)) {
                    continue;
                }
                int seq = rs.getInt("KEY_SEQ");
                ForeignKeyDef def = ForeignKeyDef.builder()
                        .name(name)
                        .catalog(rs.getString("PKTABLE_CAT"))
                        .schema(rs.getString("PKTABLE_SCHEM"))
                        // 用库里真实的名字回填，不是调用方输入的写法
                        .tableName(rs.getString("FKTABLE_NAME"))
                        .columnName(rs.getString("FKCOLUMN_NAME"))
                        .refTableName(rs.getString("PKTABLE_NAME"))
                        .refColumnName(rs.getString("PKCOLUMN_NAME"))
                        .onDelete(ruleName(rs.getInt("DELETE_RULE")))
                        .onUpdate(ruleName(rs.getInt("UPDATE_RULE")))
                        .build();
                grouped.computeIfAbsent(name, key -> new TreeMap<>()).put(seq, def);
            }
        }
    }

    /**
     * 把 JDBC 的规则码翻译成 SQL 标准关键字。
     *
     * @param code {@code importedKey*} 常量值
     * @return 规则关键字
     */
    static String ruleName(int code) {
        return switch (code) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeySetNull -> "SET NULL";
            case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
            case DatabaseMetaData.importedKeyRestrict -> "RESTRICT";
            default -> "NO ACTION";
        };
    }

    /**
     * 合法规则关键字（{@code add().onDelete(...)} 的白名单）。
     */
    private static final java.util.Set<String> RULES = java.util.Set.of(
            "CASCADE", "SET NULL", "SET DEFAULT", "RESTRICT", "NO ACTION");

    /**
     * 校验引用动作。
     *
     * @param action 动作关键字
     * @return 规范化后的关键字
     * @throws IllegalArgumentException 不在白名单内
     */
    static String checkRule(String action) {
        String normalized = action == null ? "" : action.trim().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT);
        if (!RULES.contains(normalized)) {
            throw new IllegalArgumentException("非法引用动作: " + action + "（可用: " + new java.util.TreeSet<>(RULES) + "）");
        }
        return normalized;
    }

    /**
     * 当前方言是否支持 {@code ALTER TABLE ... ADD/DROP CONSTRAINT}。
     *
     * <p>SQLite 与 DuckDB 的外键只能在 {@code CREATE TABLE} 时内联声明——
     * 两者都不接受 {@code ALTER TABLE ... ADD CONSTRAINT}（DuckDB 只在很新的版本里
     * 才部分支持，为稳妥按「不保证」处理）。这里统一判定，让 {@link #add(String)}
     * 与 {@link #drop(String)} 在发出必然失败的 SQL 之前就给出可读原因。</p>
     *
     * <p>不用「先试后捕获」的写法：失败信息来自驱动，对调用方没有指导价值；
     * 而按产品名判定能直接说清「这两个库要在建表时声明外键」。</p>
     *
     * @return true 表示可以用 ALTER 增删外键
     */
    private boolean supportsAlterConstraint() {
        String product = databaseProduct();
        if (product == null) {
            // 判不出来时按「支持」处理：主流关系库（H2/MySQL/PG/SQLServer）都支持
            return true;
        }
        String lower = product.toLowerCase(java.util.Locale.ROOT);
        return !lower.contains("sqlite") && !lower.contains("duckdb");
    }

    /**
     * 数据库产品名（用于能力判定与错误文案）。
     *
     * @return 产品名；读不到返回 null
     */
    private String databaseProduct() {
        Dialect dialect = resolveDialect();
        if (dialect != null && dialect.protocol() != null) {
            return dialect.protocol();
        }
        try (Connection conn = getConnection()) {
            return conn.getMetaData().getDatabaseProductName();
        } catch (SQLException e) {
            return null;
        }
    }

    /**
     * 引用标识符（方言引用符；拿不到方言时原样返回）。
     *
     * @param name 标识符
     * @return 引用后的标识符
     */
    protected String quote(String name) {
        Dialect dialect = resolveDialect();
        return dialect != null ? dialect.quote(name) : name;
    }

    /**
     * 解析方言。
     *
     * @return 方言；拿不到返回 null
     */
    protected Dialect resolveDialect() {
        String name = engine.getDefaultDataSourceName();
        if (name == null) {
            return null;
        }
        EngineDataSource<?> eds = engine.getDataSource(name);
        return eds != null ? eds.getDialect() : null;
    }

    /**
     * 获取 JDBC 连接。
     *
     * @return 连接
     * @throws SQLException 获取失败
     */
    protected Connection getConnection() throws SQLException {
        EngineDataSource<?> eds = engine.getDataSource(engine.getDefaultDataSourceName());
        if (eds == null) {
            throw new IllegalStateException("默认数据源未配置");
        }
        Object source = eds.getSource();
        if (source instanceof javax.sql.DataSource dataSource) {
            return dataSource.getConnection();
        }
        throw new IllegalStateException("数据源类型不支持 JDBC 连接获取");
    }

    /**
     * 执行一条 DDL。
     *
     * @param sql      语句
     * @param identity 语句身份（用于异常消息）
     */
    private void runDdl(String sql, String identity) {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(identity + " 执行失败: " + sql, e);
        }
    }

    /**
     * 外键创建构建器。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private final class CreateBuilder implements ForeignKeyCreateBuilder {

        /**
         * 外键名。
         */
        private final String fkName;

        /**
         * 当前表列。
         */
        private String column;

        /**
         * 引用表。
         */
        private String refTable;

        /**
         * 引用列。
         */
        private String refColumn;

        /**
         * 删除规则。
         */
        private String onDelete;

        /**
         * 更新规则。
         */
        private String onUpdate;

        /**
         * 构造。
         *
         * @param fkName 外键名
         */
        private CreateBuilder(String fkName) {
            this.fkName = SqlName.checkSimple(fkName, "外键名");
        }

        @Override
        public ForeignKeyCreateBuilder column(String columnName) {
            this.column = SqlName.checkSimple(columnName, "列名");
            return this;
        }

        @Override
        public ForeignKeyCreateBuilder references(String table, String column) {
            this.refTable = SqlName.checkSimple(table, "引用表名");
            this.refColumn = SqlName.checkSimple(column, "引用列名");
            return this;
        }

        @Override
        public ForeignKeyCreateBuilder onDelete(String action) {
            this.onDelete = checkRule(action);
            return this;
        }

        @Override
        public ForeignKeyCreateBuilder onUpdate(String action) {
            this.onUpdate = checkRule(action);
            return this;
        }

        @Override
        public ForeignKeyDef execute() {
            if (tableName == null) {
                throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
            }
            if (column == null) {
                throw new IllegalStateException("必须调用 column(...) 指定当前表列");
            }
            if (refTable == null || refColumn == null) {
                throw new IllegalStateException("必须调用 references(table, column)");
            }
            StringBuilder sql = new StringBuilder("ALTER TABLE ")
                    .append(quote(tableName))
                    .append(" ADD CONSTRAINT ").append(quote(fkName))
                    .append(" FOREIGN KEY (").append(quote(column)).append(")")
                    .append(" REFERENCES ").append(quote(refTable))
                    .append(" (").append(quote(refColumn)).append(")");
            if (onDelete != null) {
                sql.append(" ON DELETE ").append(onDelete);
            }
            if (onUpdate != null) {
                sql.append(" ON UPDATE ").append(onUpdate);
            }
            runDdl(sql.toString(), "添加外键 " + fkName);
            return ForeignKeyDef.builder()
                    .name(fkName)
                    .tableName(tableName)
                    .columnName(column)
                    .refTableName(refTable)
                    .refColumnName(refColumn)
                    .onDelete(onDelete)
                    .onUpdate(onUpdate)
                    .build();
        }
    }
}
