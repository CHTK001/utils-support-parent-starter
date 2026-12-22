package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.TriggerCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.TriggerDef;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.datasource.support.meta.AbstractMetaTrigger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SQL Server 触发器元数据操作。
 *
 * <p><b>读取路径</b>：{@code sys.triggers} 联 {@code sys.objects}（触发器本身也是对象，
 * 由此拿 {@code schema_id} → {@code schema 名} 与所属表 {@code parent_id}）、
 * {@code sys.trigger_events}（一个触发器可挂多个事件，按事件展开成多条定义——
 * 与 {@code TriggerDef} 单事件模型的既定展开口径一致）、
 * {@code sys.sql_modules}（触发器体；无 {@code VIEW DEFINITION} 权限时为 {@code NULL}，
 * 留 null 不伪造）。{@code is_disabled} 给出启用/禁用状态。</p>
 *
 * <p><b>与其它数据库的语义差异（本类拒绝而不静默降级的地方）</b>：</p>
 * <ul>
 *   <li><b>DML 触发器只有 AFTER，没有 BEFORE</b>（BEFORE 语义要用 INSTEAD OF 表达，
 *       而 INSTEAD OF 在 SQL Server 里只用于视图，本实现按「不支持」拒绝）。</li>
 *   <li><b>只有语句级触发</b>，没有 {@code FOR EACH ROW}；{@code forEachRow()} 显式拒绝。</li>
 *   <li>支持 {@code ENABLE/DISABLE TRIGGER}（这一点比 MySQL 强，与 PostgreSQL 同级）。</li>
 *   <li>触发器体可含多条语句（T-SQL 允许），不需要像 MySQL 那样手工包 {@code BEGIN...END}，
 *       由调用方按 T-SQL 语法直接给出。</li>
 *   <li>无注释子句，{@code comment(...)} 显式拒绝。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class SqlServerMetaTrigger extends AbstractMetaTrigger {

    /**
     * 触发器读取：按需追加表名/触发器名过滤（全部绑定参数）。
     */
    private static final String TRIGGER_SQL = """
            SELECT tr.name AS trigger_name,
                   DB_NAME() AS db_name,
                   trsch.name AS trigger_schema,
                   sch.name AS schema_name,
                   obj.name AS table_name,
                   te.type_desc AS event_name,
                   sm.definition AS body,
                   tr.is_disabled
              FROM sys.triggers tr
              JOIN sys.objects trobj ON trobj.object_id = tr.object_id
              JOIN sys.schemas trsch ON trsch.schema_id = trobj.schema_id
              JOIN sys.objects obj ON obj.object_id = tr.parent_id
              JOIN sys.schemas sch ON sch.schema_id = obj.schema_id
              JOIN sys.trigger_events te ON te.object_id = tr.object_id
              LEFT JOIN sys.sql_modules sm ON sm.object_id = tr.object_id
             WHERE tr.is_ms_shipped = 0
            """;

    /**
     * 构造方法（无触发器名上下文）。
     *
     * @param metaData 元数据入口
     * @param engine   引擎实例
     */
    public SqlServerMetaTrigger(AbstractMetaData metaData, Engine engine) {
        super(metaData, engine);
    }

    /**
     * 构造方法（带触发器名上下文，对应 {@code MetaData#trigger(String)}）。
     *
     * @param metaData    元数据入口
     * @param engine      引擎实例
     * @param triggerName 触发器名
     */
    public SqlServerMetaTrigger(AbstractMetaData metaData, Engine engine, String triggerName) {
        super(metaData, engine, triggerName);
    }

    /**
     * 列出触发器：已调用 {@code onTable(String)} 时只返回该表的触发器（多事件按事件展开）。
     *
     * @return 触发器定义列表
     * @throws IllegalStateException 查询失败
     */
    @Override
    public List<TriggerDef> list() {
        return readTriggers(null);
    }

    /**
     * 获取指定触发器定义。
     *
     * <p>一个触发器挂多个事件时按事件展开成多条定义，此处取第一条；
     * 需要全部事件请用 {@link #list()}。</p>
     *
     * @param name 触发器名，{@code null} 时使用构造期上下文
     * @return 定义，不存在返回 {@code null}
     * @throws IllegalStateException 未指定触发器名或查询失败
     */
    @Override
    public TriggerDef get(String name) {
        String target = name != null ? name : this.triggerName;
        if (target == null) {
            throw new IllegalStateException("未指定触发器名");
        }
        List<TriggerDef> defs = readTriggers(target);
        return defs.isEmpty() ? null : defs.get(0);
    }

    /**
     * 创建触发器构建器。
     *
     * @param triggerName 触发器名
     * @return 构建器
     */
    @Override
    public TriggerCreateBuilder create(String triggerName) {
        return new SqlServerTriggerCreateBuilder(triggerName);
    }

    /**
     * 删除触发器。
     *
     * <p>先按名读取定义确认存在，再按 {@code DROP TRIGGER [schema].[name]} 执行；
     * 触发器不存在时返回 {@code false} 且不发送语句。</p>
     *
     * @param triggerName 触发器名
     * @return 是否成功（触发器不存在时为 {@code false}）
     * @throws IllegalStateException 未指定触发器名或执行失败
     */
    @Override
    public boolean drop(String triggerName) {
        if (triggerName == null) {
            throw new IllegalStateException("未指定触发器名");
        }
        TriggerDef def = get(triggerName);
        if (def == null) {
            return false;
        }
        executeDdl("删除触发器 " + triggerName,
                "DROP TRIGGER " + reference(def.getSchema(), triggerName));
        return true;
    }

    /**
     * 启用触发器。
     *
     * @param triggerName 触发器名
     * @return 是否成功
     * @throws IllegalStateException 未指定触发器名、触发器不存在或执行失败
     */
    @Override
    public boolean enable(String triggerName) {
        return toggle(triggerName, true);
    }

    /**
     * 禁用触发器。
     *
     * @param triggerName 触发器名
     * @return 是否成功
     * @throws IllegalStateException 未指定触发器名、触发器不存在或执行失败
     */
    @Override
    public boolean disable(String triggerName) {
        return toggle(triggerName, false);
    }

    /**
     * 执行 ENABLE / DISABLE TRIGGER。
     *
     * <p>SQL Server 的开关语句必须同时给出触发器与所属表
     * （{@code ENABLE TRIGGER trg ON [dbo].[t]}），因此这里先读出定义拿表名。</p>
     *
     * @param triggerName 触发器名
     * @param enable      {@code true} 为启用
     * @return 是否成功
     */
    private boolean toggle(String triggerName, boolean enable) {
        if (triggerName == null) {
            throw new IllegalStateException("未指定触发器名");
        }
        TriggerDef def = get(triggerName);
        if (def == null) {
            throw new IllegalStateException("触发器不存在: " + triggerName);
        }
        String action = enable ? "ENABLE" : "DISABLE";
        String sql = action + " TRIGGER " + reference(def.getSchema(), triggerName)
                + " ON " + reference(def.getSchema(), def.getTableName());
        executeDdl((enable ? "启用" : "禁用") + "触发器 " + triggerName, sql);
        return true;
    }

    /**
     * 按条件读取触发器定义。
     *
     * @param name 触发器名过滤，{@code null} 表示不过滤
     * @return 定义列表
     * @throws IllegalStateException 查询失败
     */
    private List<TriggerDef> readTriggers(String name) {
        StringBuilder sql = new StringBuilder(TRIGGER_SQL);
        List<Object> args = new ArrayList<>(2);
        String table = splitReference(tableName)[1];
        if (table != null) {
            sql.append(" AND obj.name = ?");
            args.add(table);
        }
        if (name != null) {
            sql.append(" AND tr.name = ?");
            args.add(splitReference(name)[1]);
        }
        sql.append(" ORDER BY tr.name, te.type_desc");
        String statement = sql.toString();
        try (Connection connection = connection();
             PreparedStatement prepared = connection.prepareStatement(statement)) {
            bind(prepared, args);
            try (ResultSet resultSet = prepared.executeQuery()) {
                List<TriggerDef> defs = new ArrayList<>();
                while (resultSet.next()) {
                    defs.add(mapTrigger(resultSet));
                }
                return defs;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("SQL Server 查询触发器失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 结果集映射。
     *
     * @param rs 结果集
     * @return 触发器定义
     * @throws SQLException 读取失败
     */
    private static TriggerDef mapTrigger(ResultSet rs) throws SQLException {
        TriggerDef def = new TriggerDef();
        def.setName(rs.getString("trigger_name"));
        def.setCatalog(rs.getString("db_name"));
        // schema 与 tableName 成对使用，统一取所属表的 schema
        def.setSchema(rs.getString("schema_name"));
        def.setTableName(rs.getString("table_name"));
        // SQL Server DML 触发器只有 AFTER；事件名（INSERT/UPDATE/DELETE）即时机
        def.setTiming("AFTER");
        def.setEvent(rs.getString("event_name"));
        def.setBody(rs.getString("body"));
        // SQL Server 只有语句级触发
        def.setForEachRow(false);
        def.setStatus(rs.getBoolean("is_disabled") ? "DISABLED" : "ENABLED");
        return def;
    }

    /**
     * 取当前引擎默认数据源的连接。
     *
     * @return JDBC 连接（调用方负责关闭）
     * @throws SQLException         获取连接失败
     * @throws IllegalStateException 默认数据源缺失或不是 JDBC 数据源
     */
    private Connection connection() throws SQLException {
        Engine target = engine != null ? engine : metaData.getEngine();
        if (target != null) {
            EngineDataSource<?> source = target.getDataSource(target.getDefaultDataSourceName());
            if (source != null && source.getSource() instanceof DataSource value) {
                return value.getConnection();
            }
        }
        throw new IllegalStateException("默认数据源未配置或不是 JDBC 数据源，无法执行 SQL Server 触发器操作");
    }

    /**
     * 执行一条 DDL 语句。
     *
     * @param context 业务上下文，用于错误信息
     * @param sql     DDL 语句
     * @throws IllegalStateException 执行失败
     */
    private void executeDdl(String context, String sql) {
        try (Connection connection = connection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException exception) {
            throw new IllegalStateException("SQL Server " + context + " 失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 绑定参数，{@code null} 视为空列表。
     *
     * @param statement 预编译语句
     * @param args      参数列表
     * @throws SQLException 绑定失败
     */
    private static void bind(PreparedStatement statement, List<?> args) throws SQLException {
        if (args == null) {
            return;
        }
        for (int index = 0; index < args.size(); index++) {
            statement.setObject(index + 1, args.get(index));
        }
    }

    /**
     * 拼出带 schema 限定的引用名；schema 未知时退回裸名。
     *
     * @param schema 所属 schema，允许 {@code null}
     * @param name   对象名，允许 {@code dbo.name} 形式
     * @return 方括号引用后的完整名称
     */
    private static String reference(String schema, String name) {
        String[] parts = splitReference(name);
        String effectiveSchema = schema != null && !schema.isBlank() ? schema : parts[0];
        return effectiveSchema == null || effectiveSchema.isBlank()
                ? quoteIdentifier(parts[1])
                : quoteIdentifier(effectiveSchema) + "." + quoteIdentifier(parts[1]);
    }

    /**
     * 把 {@code schema.name} 拆成两段；已带方括号的整体名不拆。
     *
     * @param name 原始名称，允许 {@code null}
     * @return 长度恒为 2 的数组：{@code [schema 或 null, name]}
     */
    private static String[] splitReference(String name) {
        if (name == null) {
            return new String[]{null, null};
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("[")) {
            return new String[]{null, trimmed.isEmpty() ? null : trimmed};
        }
        int dot = trimmed.indexOf('.');
        if (dot < 0) {
            return new String[]{null, trimmed};
        }
        String schema = trimmed.substring(0, dot).trim();
        String rest = trimmed.substring(dot + 1).trim();
        return new String[]{schema.isEmpty() ? null : schema, rest};
    }

    /**
     * 按 SQL Server 规则引用单个标识符（内部 {@code ]} 加倍）。
     *
     * @param identifier 标识符
     * @return 引用后的标识符
     * @throws IllegalArgumentException 标识符为空或含控制字符
     */
    private static String quoteIdentifier(String identifier) {
        if (identifier == null || identifier.isEmpty()) {
            throw new IllegalArgumentException("标识符不能为空");
        }
        identifier.codePoints().forEach(codePoint -> {
            if (codePoint < 0x20 || codePoint == 0x7f) {
                throw new IllegalArgumentException("标识符含非法控制字符");
            }
        });
        return "[" + identifier.replace("]", "]]") + "]";
    }

    /**
     * 校验并归一事件名。
     *
     * @param event 事件
     * @return 大写事件名
     * @throws IllegalArgumentException 非 INSERT/UPDATE/DELETE
     */
    private String checkEvent(String event) {
        String upper = event == null ? "" : event.trim().toUpperCase(Locale.ROOT);
        if (!"INSERT".equals(upper) && !"UPDATE".equals(upper) && !"DELETE".equals(upper)) {
            throw new IllegalArgumentException("SQL Server 触发事件仅支持 INSERT / UPDATE / DELETE，实际为: " + event);
        }
        return upper;
    }

    /**
     * SQL Server 建触发器链式构建器。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private final class SqlServerTriggerCreateBuilder implements TriggerCreateBuilder {

        /**
         * 触发器名。
         */
        private final String targetTriggerName;

        /**
         * 所属表。
         */
        private String targetTable;

        /**
         * 事件。
         */
        private String targetEvent;

        /**
         * 触发器体。
         */
        private String triggerBody;

        /**
         * 是否禁用态创建。
         */
        private boolean createDisabled;

        /**
         * 构造。
         *
         * @param targetTriggerName 触发器名
         */
        private SqlServerTriggerCreateBuilder(String targetTriggerName) {
            this.targetTriggerName = targetTriggerName;
        }

        @Override
        public TriggerCreateBuilder onTable(String table) {
            this.targetTable = table;
            return this;
        }

        /**
         * SQL Server DML 触发器无 BEFORE，拒绝。
         *
         * @param event 事件
         * @return 不返回
         * @throws UnsupportedOperationException 恒抛
         */
        @Override
        public TriggerCreateBuilder before(String event) {
            throw new UnsupportedOperationException(
                    "SQL Server DML 触发器不支持 BEFORE（只有 AFTER；BEFORE 语义要用 INSTEAD OF 表达，"
                            + "而 INSTEAD OF 在 SQL Server 里只用于视图）");
        }

        @Override
        public TriggerCreateBuilder after(String event) {
            this.targetEvent = checkEvent(event);
            return this;
        }

        /**
         * INSTEAD OF 仅用于视图，本实现拒绝。
         *
         * @param event 事件
         * @return 不返回
         * @throws UnsupportedOperationException 恒抛
         */
        @Override
        public TriggerCreateBuilder insteadOf(String event) {
            throw new UnsupportedOperationException("SQL Server 的 INSTEAD OF 触发器仅用于视图，本实现不支持");
        }

        /**
         * SQL Server 只有语句级触发，拒绝。
         *
         * @return 不返回
         * @throws UnsupportedOperationException 恒抛
         */
        @Override
        public TriggerCreateBuilder forEachRow() {
            throw new UnsupportedOperationException("SQL Server 触发器只有语句级（FOR EACH STATEMENT），无 FOR EACH ROW");
        }

        @Override
        public TriggerCreateBuilder forEachStatement() {
            return this;
        }

        @Override
        public TriggerCreateBuilder body(String body) {
            this.triggerBody = body;
            return this;
        }

        @Override
        public TriggerCreateBuilder enable() {
            this.createDisabled = false;
            return this;
        }

        @Override
        public TriggerCreateBuilder disable() {
            this.createDisabled = true;
            return this;
        }

        /**
         * SQL Server 无触发器注释子句，拒绝。
         *
         * @param comment 注释
         * @return 不返回
         * @throws UnsupportedOperationException 恒抛
         */
        @Override
        public TriggerCreateBuilder comment(String comment) {
            throw new UnsupportedOperationException("SQL Server 触发器没有注释子句");
        }

        @Override
        public TriggerDef execute() {
            if (targetTable == null) {
                throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
            }
            if (targetEvent == null) {
                throw new IllegalStateException("未指定触发事件，请先调用 after(String)");
            }
            if (triggerBody == null || triggerBody.trim().isEmpty()) {
                throw new IllegalStateException("触发器体不能为空");
            }
            String sql = "CREATE TRIGGER " + reference(null, targetTriggerName)
                    + " ON " + reference(null, targetTable)
                    + " AFTER " + targetEvent + "\nAS\n" + triggerBody.trim();
            executeDdl("创建触发器 " + targetTriggerName, sql);
            if (createDisabled) {
                toggle(splitReference(targetTriggerName)[1], false);
            }
            return get(splitReference(targetTriggerName)[1]);
        }
    }
}
