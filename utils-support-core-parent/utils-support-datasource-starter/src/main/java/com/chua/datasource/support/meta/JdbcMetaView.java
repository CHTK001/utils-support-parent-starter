package com.chua.datasource.support.meta;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.ViewAlterBuilder;
import com.chua.common.support.lang.datasource.meta.ViewCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.ViewDef;
import com.chua.common.support.utils.StringUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import com.chua.common.support.collection.wrap.Wraps;

/**
 * 通用 JDBC 视图元数据操作，读取走 {@link DatabaseMetaData}、写入走标准 DDL。
 *
 * <p><b>为什么需要</b>：H2 / SQLite / DuckDB 都支持视图，但此前各自
 * {@code meta().view()} 直接抛「暂不支持」。本类用标准 JDBC 元数据
 * （{@code getTables(type=VIEW)}）列视图、用 {@code CREATE VIEW} /
 * {@code DROP VIEW} 标准语法写，三家共用一份实现。</p>
 *
 * <p><b>能力边界（不要当缺陷报）</b>：标准 JDBC 元数据只暴露视图名与 catalog/schema，
 * <b>不提供视图的 SELECT 定义</b>——{@code ViewDef.definition} 在读取路径上恒为
 * {@code null}，而不是去解析各家私有的系统表。需要定义文本时用
 * {@code drop() + create(...)} 重建，或改用方言专用实现（如 {@code MysqlMetaView}）。
 * {@code updatable} / {@code checkOption} / {@code comment} 同理保持默认。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class JdbcMetaView extends AbstractMetaView {

    /**
     * 构造方法（无视图名上下文）。
     *
     * @param metaData 元数据入口
     * @param engine   引擎实例
     */
    public JdbcMetaView(AbstractMetaData metaData, Engine engine) {
        super(metaData, engine);
    }

    /**
     * 构造方法（带视图名上下文）。
     *
     * @param metaData 元数据入口
     * @param engine   引擎实例
     * @param viewName 视图名
     */
    public JdbcMetaView(AbstractMetaData metaData, Engine engine, String viewName) {
        super(metaData, engine, viewName);
    }

    /**
     * 列出当前库下的所有视图。
     *
     * @return 视图定义列表（按视图名升序）
     * @throws IllegalStateException 读取失败
     */
    @Override
    public List<ViewDef> list() {
        return readViews(null);
    }

    /**
     * 获取当前上下文视图的定义。
     *
     * @return 视图定义；视图不存在时返回 {@code null}
     * @throws IllegalStateException 未指定视图名或读取失败
     */
    @Override
    public ViewDef get() {
        if (viewName == null) {
            throw new IllegalStateException("未指定视图名，请先调用 meta().view(String)");
        }
        List<ViewDef> views = readViews(viewName);
        return views.isEmpty() ? null : views.getFirst();
    }

    @Override
    public ViewCreateBuilder create(String viewName) {
        return new JdbcViewCreateBuilder(this, viewName);
    }

    /**
     * 修改视图：标准 SQL 没有 {@code ALTER VIEW}（仅 Oracle/PostgreSQL 等部分支持），
     * 统一按「删了重建」实现，与 {@code CREATE OR REPLACE} 等价。
     *
     * @return 变更构建器
     */
    @Override
    public ViewAlterBuilder alter() {
        return new JdbcViewAlterBuilder(this);
    }

    /**
     * 删除当前上下文视图。
     *
     * @return true 表示执行成功
     * @throws IllegalStateException 未指定视图名或执行失败
     */
    @Override
    public boolean drop() {
        if (viewName == null) {
            throw new IllegalStateException("未指定视图名");
        }
        return execute("DROP VIEW IF EXISTS " + quote(SqlName.checkSimple(viewName, "视图名")));
    }

    /**
     * 按视图名读取视图定义（名称为过滤条件，{@code null} 表示全部）。
     *
     * @param name 视图名过滤
     * @return 视图定义列表
     * @throws IllegalStateException 读取失败
     */
    private List<ViewDef> readViews(String name) {
        List<ViewDef> result = Wraps.list();
        try (Connection conn = getConnection()) {
            DatabaseMetaData dbmd = conn.getMetaData();
            String catalog = conn.getCatalog();
            String schema = conn.getSchema();
            // 标准元数据用 "VIEW" 类型标记视图；个别驱动要求大小写匹配，故两种都试
            for (String type : new String[]{"VIEW", "view"}) {
                try (ResultSet rs = dbmd.getTables(catalog, schema, name, new String[]{type})) {
                    while (rs.next()) {
                        String tableName = rs.getString("TABLE_NAME");
                        if (StringUtils.isEmpty(tableName)) {
                            continue;
                        }
                        if (name != null && !name.equals(tableName)) {
                            continue;
                        }
                        ViewDef def = new ViewDef();
                        def.setName(tableName);
                        def.setCatalog(trimToNull(rs.getString("TABLE_CAT")));
                        def.setSchema(trimToNull(rs.getString("TABLE_SCHEM")));
                        // 标准元数据不提供视图 SELECT 定义，保持 null（不解析私有系统表）
                        result.add(def);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("读取视图失败", e);
        }
        return result;
    }

    /**
     * 空串归一为 null。
     *
     * @param value 原值
     * @return null 或原值
     */
    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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
            throw new IllegalStateException("执行视图 DDL 失败: " + sql, e);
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
        String source = engine.getDefaultDataSourceName();
        if (source == null) {
            return null;
        }
        EngineDataSource<?> eds = engine.getDataSource(source);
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
     * 按视图名重读字典，供构建器回填返回值。
     *
     * @param name 视图名
     * @return 视图定义；不存在时返回 null
     */
    private ViewDef reload(String name) {
        return readViews(name).stream().filter(v -> name.equals(v.getName())).findFirst().orElse(null);
    }

    /**
     * 通用建视图链式构建器，生成标准 {@code CREATE VIEW} 语句。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class JdbcViewCreateBuilder implements ViewCreateBuilder {

        /**
         * 所属视图元数据入口
         */
        private final JdbcMetaView metaView;

        /**
         * 视图名
         */
        private final String viewName;

        /**
         * SELECT 定义
         */
        private String definition;

        /**
         * 是否使用 OR REPLACE
         */
        private boolean orReplace;

        /**
         * 构造构建器。
         *
         * @param metaView 所属视图元数据入口
         * @param viewName 视图名
         */
        JdbcViewCreateBuilder(JdbcMetaView metaView, String viewName) {
            this.metaView = metaView;
            this.viewName = viewName;
        }

        @Override
        public ViewCreateBuilder definition(String definition) {
            this.definition = definition;
            return this;
        }

        @Override
        public ViewCreateBuilder orReplace() {
            this.orReplace = true;
            return this;
        }

        @Override
        public ViewCreateBuilder comment(String comment) {
            throw new UnsupportedOperationException("标准 CREATE VIEW 不支持视图注释");
        }

        @Override
        public ViewCreateBuilder updatable() {
            throw new UnsupportedOperationException("标准 CREATE VIEW 不支持显式可更新性声明");
        }

        @Override
        public ViewCreateBuilder checkOption(String checkOption) {
            // SQLite 不支持 CHECK OPTION；H2 / DuckDB 语法也不同，标准路径不带该子句
            throw new UnsupportedOperationException("标准 CREATE VIEW 路径不支持 CHECK OPTION，请改用方言专用实现");
        }

        /**
         * 执行建视图语句，并以字典读回结果作为返回值。
         *
         * <p><b>为什么定义文本不做标识符处理</b>：{@code definition} 是调用方给的完整
         * SELECT，里面的表名/列名引用规则由调用方与数据库共同决定——引擎既不知道
         * 这些标识符在库里的真实大小写，也不该替调用方改写 SQL（改错就是另一种错）。
         * 视图名由本构建器负责引用，SELECT 原文原样拼入。</p>
         *
         * @return 落库后的视图定义
         * @throws IllegalStateException 定义为空或执行失败
         */
        @Override
        public ViewDef execute() {
            if (StringUtils.isEmpty(definition)) {
                throw new IllegalStateException("视图定义不能为空");
            }
            String safeView = SqlName.checkSimple(viewName, "视图名");
            String prefix = orReplace ? "CREATE OR REPLACE VIEW " : "CREATE VIEW ";
            String sql = prefix + metaView.quote(safeView) + " AS " + definition;
            if (orReplace) {
                // 部分库（SQLite）不认 OR REPLACE，先删再建以保证语义一致
                try {
                    metaView.execute(sql);
                    ViewDef created = metaView.reload(safeView);
                    if (created != null) {
                        return created;
                    }
                } catch (IllegalStateException replaceFailed) {
                    metaView.execute("DROP VIEW IF EXISTS " + metaView.quote(safeView));
                    metaView.execute("CREATE VIEW " + metaView.quote(safeView) + " AS " + definition);
                    ViewDef created = metaView.reload(safeView);
                    if (created != null) {
                        return created;
                    }
                }
            } else {
                metaView.execute(sql);
                ViewDef created = metaView.reload(safeView);
                if (created != null) {
                    return created;
                }
            }
            // 驱动不回填字典时返回已确认的意图，避免调用方拿到 null 误判失败
            ViewDef fallback = new ViewDef();
            fallback.setName(safeView);
            fallback.setDefinition(definition);
            return fallback;
        }
    }

    /**
     * 通用改视图链式构建器：标准 SQL 下按「删了重建」实现。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class JdbcViewAlterBuilder implements ViewAlterBuilder {

        /**
         * 所属视图元数据入口
         */
        private final JdbcMetaView metaView;

        /**
         * 新的 SELECT 定义
         */
        private String definition;

        /**
         * 新视图名
         */
        private String newName;

        /**
         * 构造构建器。
         *
         * @param metaView 所属视图元数据入口
         */
        JdbcViewAlterBuilder(JdbcMetaView metaView) {
            this.metaView = metaView;
        }

        @Override
        public ViewAlterBuilder definition(String definition) {
            this.definition = definition;
            return this;
        }

        @Override
        public ViewAlterBuilder renameTo(String newName) {
            this.newName = newName;
            return this;
        }

        /**
         * 执行变更：先按需删旧建新（改名同理），再读回定义。
         *
         * @return 变更后的视图定义
         * @throws IllegalStateException 未指定视图名、无任何变更或执行失败
         */
        @Override
        public ViewDef execute() {
            if (metaView.viewName == null) {
                throw new IllegalStateException("未指定视图名，请先调用 meta().view(String)");
            }
            if (StringUtils.isEmpty(definition) && StringUtils.isEmpty(newName)) {
                throw new IllegalStateException("没有需要执行的变更");
            }
            String source = SqlName.checkSimple(metaView.viewName, "视图名");
            String target = StringUtils.isNotEmpty(newName)
                    ? SqlName.checkSimple(newName, "视图名")
                    : source;
            String createDefinition = definition;
            if (StringUtils.isEmpty(createDefinition)) {
                ViewDef existing = metaView.reload(source);
                createDefinition = existing == null ? null : existing.getDefinition();
            }
            if (StringUtils.isEmpty(createDefinition)) {
                throw new IllegalStateException("未提供新的视图定义，且无法从字典读回原定义"
                        + "（标准 JDBC 元数据不含视图 SELECT 文本），请显式调用 definition(String)");
            }
            metaView.execute("DROP VIEW IF EXISTS " + metaView.quote(source));
            metaView.execute("CREATE VIEW " + metaView.quote(target) + " AS " + createDefinition);
            ViewDef created = metaView.reload(target);
            if (created != null) {
                metaView.viewName = target;
                return created;
            }
            ViewDef fallback = new ViewDef();
            fallback.setName(target);
            fallback.setDefinition(createDefinition);
            metaView.viewName = target;
            return fallback;
        }
    }
}
