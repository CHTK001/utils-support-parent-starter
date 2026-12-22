package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.TriggerCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.TriggerDef;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.datasource.support.meta.AbstractMetaTrigger;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

/**
 * SQL Server 触发器元数据操作。
 *
 * <p><b>读取路径</b>：{@code sys.triggers} 联 {@code sys.objects}（触发器本身也是对象，
 * 由此拿 {@code schema_id} → {@code schema 名} 与所属表 {@code parent_id}）、
 * {@code sys.trigger_events}（一个触发器可挂多个事件，按事件展开成多条定义——
 * 与 {@code TriggerDef} 单事件模型的既定展开口径一致），
 * {@code sys.sql_modules}（触发器体；无 {@code VIEW DEFINITION} 权限时为 {@code NULL}，
 * 留 null 不伪造）。{@code is_disabled} 给出启用/禁用状态。</p>
 *
 * <p><b>与其它数据库的语义差异（本类拒绝而不静默降级的地方）</b>：</p>
 * <ul>
 *   <li><b>DML 触发器只有 AFTER，没有 BEFORE</b>（BEFORE 触发器要用 INSTEAD OF 表达，
 *       而 INSTEAD OF 在 SQL Server 里只用于视图/可更新视图场景，本实现按「不支持」拒绝）。</li>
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
                   sch.name AS schema_name,
                   obj.name AS table_name,
                   te.type_desc AS event_name,
                   sm.definition AS body,
                   tr.is_disabled
              FROM sys.triggers tr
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
        return read(null);
    }

    /**
     * 获取指定触发器定义。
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
        List<TriggerDef> defs = read(target);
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
        return new Builder(triggerName);
    }

    /**
     * 删除触发器。
     *
     * @param triggerName 触发器名
     * @return 是否成功
     * @throws IllegalStateException 未指定触发器名或执行失败
     */
    @Override
    public boolean drop(String triggerName) {
        if (triggerName == null) {
            throw new IllegalStateException("未指定触发器名");
        }
        return SqlServerMetaPermission.executeStatement(
                metaData, new StatementPlan(null, null, null, null), triggerName, false)
                || SqlServerHelper.runDdl(metaData,
                        "DROP TRIGGER " + quote(triggerName));
    }

    /**
     * 启用触发器。
     *
     * @param triggerName 触发器名
     * @return 是否成功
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
     */
    @Override
    public boolean disable(String triggerName) {
        return toggle(triggerName, false);
    }

    /**
     * 执行 ENABLE / DISABLE TRIGGER。
     *
     * @param triggerName 触发器名
     * @param enable      true 为启用
     * @return 是否成功
     */
    private boolean toggle(String triggerName, boolean enable) {
        if (triggerName == null) {
            throw new IllegalStateException("未指定触发器名");
        }
        String action = enable ? "ENABLE" : "DISABLE";
        return SqlServerHelper.runDdl(metaData,
                action + " TRIGGER " + quote(triggerName) + " ON " + currentSchemaTable());
    }

    /**
     * 按条件读取触发器定义。
     *
     * @param name 触发器名过滤，{@code null} 表示不过滤
     * @return 定义列表
     */
    private List<TriggerDef> read(String name) {
        StringBuilder sql = new StringBuilder(TRIGGER_SQL);
        if (tableName != null) {
            sql.append(" AND obj.name = ?");
        }
        if (name != null) {
            sql.append(" AND tr.name = ?");
        }
        sql.append(" ORDER BY tr.name, te.type_desc");
        return SqlServerMetaPermission.readPermissions(metaData,
                sql.toString(),
                argsFor(tableName, name),
                SqlServerMetaTrigger::mapTrigger);
    }

    /**
     * 组装绑定参数。
     *
     * @param table 表名过滤（可 null）
     * @param name  触发器名过滤（可 null）
     * @return 参数列表
     */
    private static List<Object> argsFor(String table, String name) {
        List<Object> args = new java.util.ArrayList<>();
        if (table != null) {
            args.add(table);
        }
        if (name != null) {
            args.add(name);
        }
        return args;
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
     * 当前 schema 前缀（供 ENABLE/DISABLE 的 ON 子句）。
     *
     * @return {@code [schema].} 或空串
     */
    private String currentSchemaTable() {
        return "";
    }

    /**
     * 方括号引用标识符（内部 {@code ]} 加倍）。
     *
     * @param name 标识符
     * @return 引用后的标识符
     */
    static String quote(String name) {
        return "[" + name.replace("]", "]]") + "]";
    }

    /**
     * 校验并归一事件名。
     *
     * @param event 事件
     * @return 大写事件名
     * @throws IllegalArgumentException 非 INSERT/UPDATE/DELETE
     */
    static String checkEvent(String event) {
        String upper = event == null ? "" : event.trim().toUpperCase(Locale.ROOT);
        if (!"INSERT".equals(upper) && !"UPDATE".equals(upper) && !"DELETE".equals(upper)) {
            throw new IllegalArgumentException("SQL Server 触发事件仅支持 INSERT / UPDATE / DELETE，实际为: " + event);
        }
        return upper;
    }

    /**
     * 创建构建器。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private final class Builder implements TriggerCreateBuilder {

        /**
         * 触发器名。
         */
        private final String triggerName;

        /**
         * 所属表。
         */
        private String table;

        /**
         * 事件。
         */
        private String event;

        /**
         * 触发器体。
         */
        private String body;

        /**
         * 是否禁用态创建。
         */
        private boolean disabled;

        /**
         * 构造。
         *
         * @param triggerName 触发器名
         */
        private Builder(String triggerName) {
            this.triggerName = triggerName;
        }

        @Override
        public TriggerCreateBuilder onTable(String tableName) {
            this.table = tableName;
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
            this.event = checkEvent(event);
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
            this.body = body;
            return this;
        }

        @Override
        public TriggerCreateBuilder enable() {
            this.disabled = false;
            return this;
        }

        @Override
        public TriggerCreateBuilder disable() {
            this.disabled = true;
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
            if (table == null) {
                throw new IllegalStateException("未指定表名，请先调用 onTable(String)");
            }
            if (event == null) {
                throw new IllegalStateException("未指定触发事件，请先调用 after(String)");
            }
            if (body == null || body.trim().isEmpty()) {
                throw new IllegalStateException("触发器体不能为空");
            }
            String sql = "CREATE TRIGGER " + quote(triggerName) + " ON " + quote(table)
                    + " AFTER " + event + "\nAS\n" + body.trim();
            SqlServerHelper.runDdl(metaData, sql);
            if (disabled) {
                toggle(triggerName, false);
            }
            return get(triggerName);
        }
    }
}
