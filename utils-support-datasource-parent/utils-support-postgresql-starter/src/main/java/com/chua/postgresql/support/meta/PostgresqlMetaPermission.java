package com.chua.postgresql.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.meta.GrantBuilder;
import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.RevokeBuilder;
import com.chua.common.support.lang.datasource.meta.model.PermissionDef;
import com.chua.datasource.support.meta.AbstractMetaData;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * PostgreSQL 的 {@link MetaPermission} 实现。
 *
 * <p><b>作用域必须真的生效</b>：{@link #onTable(String)} / {@link #onColumn(String, String)}
 * 不是装饰——不调用任何一个表示全局（{@code GRANT ... ON DATABASE db}），调用 {@code onTable}
 * 表示库内该表（{@code ON TABLE schema.t}），调用 {@code onColumn} 表示列级
 * （{@code GRANT UPDATE (col) ON TABLE schema.t}）。把表级授权静默升级成全局授权属安全缺陷，
 * 本实现严格按调用方指定的作用域下发，不支持的作用域显式抛异常。</p>
 *
 * <p><b>读路径（list / listByUser）</b>：合并三张系统视图，覆盖 PG 权限的三个层级——</p>
 * <ul>
 *   <li>{@code information_schema.role_table_grants} → 表/视图级授权；
 *       可转授标记取 {@code is_grantable='YES'}。</li>
 *   <li>{@code information_schema.column_privileges} → 列级授权（{@code privilegeType=COLUMN}）。</li>
 *   <li>{@code information_schema.role_usage_grants} → schema 级 {@code USAGE}
 *       （{@code privilegeType=SCHEMA}）。<strong>这一层最容易被漏掉</strong>：
 *       PG 里只授 {@code SELECT ON TABLE} 而不授 schema {@code USAGE} 时，查询仍会被拒——
 *       漏读会让运维看到「权限都授了却查不了」，因此必须一并返回。</li>
 * </ul>
 *
 * <p><b>刻意不做的</b>：</p>
 * <ul>
 *   <li><b>不含继承来的权限</b>：PG 的 role 可以 {@code GRANT role_a TO role_b} 继承其全部权限。
 *       这里只报<strong>直接授予</strong>的条目，不把继承来的摊平进来——摊平会让
 *       {@code REVOKE} 时对着继承来源下手（改错对象），也会让同一权限出现多行看不出归属。
 *       需要看继承效果请查 {@code pg_auth_members}。</li>
 *   <li><b>不含 owner 隐含权限</b>：对象属主天然拥有全部权限但不产生 {@code *_grants} 行，
 *       这里如实不报。</li>
 *   <li><b>不含默认权限（{@code ALTER DEFAULT PRIVILEGES}）</b>：它作用于未来创建的对象，
 *       不是当前对象的实际授权。</li>
 * </ul>
 *
 * <p><b>安全口径</b>：角色名走 {@link PostgresqlMetaUser#requireRoleName(String)} 校验后
 * 用 {@link PostgresqlMetaData#quote(String)} 引用；schema / 表 / 列同样引用。
 * 权限名走白名单（{@link #checkPrivileges}），只接受 PG 真实存在的那几个关键字。
 * 异常文案只描述语句身份，不含敏感内容。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class PostgresqlMetaPermission implements MetaPermission {

    /**
     * 合法的表/列级权限名（PG 的 GRANT 只接受这些，外加 ALL）。
     */
    private static final Set<String> TABLE_PRIVILEGES = Set.of(
            "SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN");

    /**
     * 合法的 schema 级权限名。
     */
    private static final Set<String> SCHEMA_PRIVILEGES = Set.of("USAGE", "CREATE");

    /**
     * 元数据入口。
     */
    private final AbstractMetaData metaData;

    /**
     * 目标角色（{@code null} 表示尚未指定）。
     */
    private String user;

    /**
     * 目标表（{@code null} 表示未限定表）。
     */
    private String table;

    /**
     * 目标列（{@code null} 表示未限定列）。
     */
    private String column;

    /**
     * 是否已把作用域限定到 schema（{@code onSchema}）。
     */
    private boolean schemaScoped;

    /**
     * 构造权限元数据。
     *
     * @param metaData 元数据入口
     */
    public PostgresqlMetaPermission(AbstractMetaData metaData) {
        this.metaData = metaData;
    }

    /**
     * 列出当前库下可直接读到的全部权限（表级 + 列级 + schema USAGE）。
     *
     * @return 权限定义列表
     */
    @Override
    public List<PermissionDef> list() {
        String schema = currentSchema(metaData);
        List<PermissionDef> result = new ArrayList<>();
        result.addAll(listTableGrants(metaData, schema, null));
        result.addAll(listColumnGrants(metaData, schema, null));
        result.addAll(listSchemaGrants(metaData, null));
        return result;
    }

    /**
     * 列出指定角色被直接授予的权限。
     *
     * @param username 角色名
     * @return 权限定义列表
     */
    @Override
    public List<PermissionDef> listByUser(String username) {
        String role = PostgresqlMetaUser.requireRoleName(username);
        String schema = currentSchema(metaData);
        List<PermissionDef> result = new ArrayList<>();
        result.addAll(listTableGrants(metaData, schema, role));
        result.addAll(listColumnGrants(metaData, schema, role));
        result.addAll(listSchemaGrants(metaData, role));
        return result;
    }

    @Override
    public MetaPermission toUser(String username) {
        this.user = PostgresqlMetaUser.requireRoleName(username);
        return this;
    }

    @Override
    public MetaPermission onTable(String tableName) {
        if (tableName == null || tableName.trim().isEmpty()) {
            throw new IllegalArgumentException("表名不能为空");
        }
        this.table = tableName;
        this.column = null;
        this.schemaScoped = false;
        return this;
    }

    @Override
    public MetaPermission onColumn(String tableName, String columnName) {
        if (tableName == null || tableName.trim().isEmpty()) {
            throw new IllegalArgumentException("表名不能为空");
        }
        if (columnName == null || columnName.trim().isEmpty()) {
            throw new IllegalArgumentException("列名不能为空");
        }
        this.table = tableName;
        this.column = columnName;
        this.schemaScoped = false;
        return this;
    }

    /**
     * 把作用域限定到当前 schema（{@code GRANT USAGE/CREATE ON SCHEMA ...}）。
     *
     * <p>PG 的 schema 级授权与表级授权是不同的对象，表名位置放不下这个语义，
     * 因此单独提供入口。</p>
     *
     * @return this
     */
    public MetaPermission onSchema() {
        this.table = null;
        this.column = null;
        this.schemaScoped = true;
        return this;
    }

    @Override
    public GrantBuilder grant(String privileges) {
        Scope scope = scope();
        return new GrantStep(metaData, user, validate(privileges, scope), scope, targetOf(scope));
    }

    @Override
    public RevokeBuilder revoke(String privileges) {
        Scope scope = scope();
        return new RevokeStep(metaData, user, validate(privileges, scope), scope, targetOf(scope));
    }

    /**
     * 按作用域构造目标快照。
     *
     * <p><b>schema 不在这里解析</b>：{@code grant()/revoke()} 必须能在没有任何数据库连接时
     * 完成构建（离线校验、先建后执行），因此这里只记下「用哪个 schema」的意图，
     * 真正调 {@code current_schema()} 推迟到 {@code execute()}。曾在这里直接查
     * {@code current_schema()}，导致离线构建立刻要求可用连接。</p>
     *
     * @param scope 作用域
     * @return 目标快照（schema 为 null 表示执行时取 current_schema）
     */
    private Target targetOf(Scope scope) {
        return new Target(table, column);
    }

    // ==================== 作用域 ====================

    /**
     * 计算当前链式状态对应的作用域。
     *
     * @return 作用域
     */
    private Scope scope() {
        if (schemaScoped) {
            return Scope.SCHEMA;
        }
        if (column != null) {
            return Scope.COLUMN;
        }
        if (table != null) {
            return Scope.TABLE;
        }
        return Scope.DATABASE;
    }

    /**
     * 权限作用域。
     */
    enum Scope {

        /**
         * 库级（{@code GRANT ... ON DATABASE db}）。
         */
        DATABASE,

        /**
         * schema 级（{@code GRANT ... ON SCHEMA s}）。
         */
        SCHEMA,

        /**
         * 表级（{@code GRANT ... ON TABLE s.t}）。
         */
        TABLE,

        /**
         * 列级（{@code GRANT UPDATE (c) ON TABLE s.t}）。
         */
        COLUMN
    }

    /**
     * 校验权限列表并返回规范化文本。
     *
     * @param privileges 权限列表，如 {@code "SELECT, INSERT"}
     * @param scope      作用域（决定可用权限名集合）
     * @return 规范化后的权限列表
     * @throws IllegalArgumentException 权限名为空或不在该作用域的白名单内
     */
    static String validate(String privileges, Scope scope) {
        if (privileges == null || privileges.trim().isEmpty()) {
            throw new IllegalArgumentException("权限列表不能为空");
        }
        Set<String> allowed = switch (scope) {
            case DATABASE, SCHEMA -> SCHEMA_PRIVILEGES;
            case TABLE, COLUMN -> TABLE_PRIVILEGES;
        };
        List<String> checked = new ArrayList<>();
        for (String raw : privileges.split(",")) {
            String item = raw.trim().toUpperCase(Locale.ROOT);
            if (item.isEmpty()) {
                throw new IllegalArgumentException("权限列表含空项");
            }
            if ("ALL".equals(item) || "ALL PRIVILEGES".equals(item)) {
                checked.add("ALL");
                continue;
            }
            if (!allowed.contains(item)) {
                throw new IllegalArgumentException("作用域 " + scope + " 不接受权限名: " + item
                        + "（可用: " + new java.util.TreeSet<>(allowed) + " 或 ALL）");
            }
            checked.add(item);
        }
        // 去重但保序
        return String.join(", ", new LinkedHashSet<>(checked));
    }

    // ==================== 读路径 ====================

    /**
     * 读表级授权。
     *
     * @param metaData 元数据入口
     * @param schema   模式名
     * @param grantee  被授权角色；{@code null} 表示不限
     * @return 权限定义列表
     */
    static List<PermissionDef> listTableGrants(AbstractMetaData metaData, String schema, String grantee) {
        String sql = "SELECT grantee, table_name, privilege_type, is_grantable"
                + " FROM information_schema.role_table_grants"
                + " WHERE table_schema = ?"
                + (grantee == null ? "" : " AND grantee = ?")
                + " ORDER BY grantee, table_name, privilege_type";
        List<Object> args = new ArrayList<>();
        args.add(schema);
        if (grantee != null) {
            args.add(grantee);
        }
        return PostgresqlMetaData.query(metaData, "列出 PostgreSQL 表级权限", sql, args, rs ->
                PermissionDef.builder()
                        .user(rs.getString("grantee"))
                        .privilegeType("TABLE")
                        .databaseName(schema)
                        .tableName(rs.getString("table_name"))
                        .privilege(rs.getString("privilege_type"))
                        .grantable("YES".equalsIgnoreCase(rs.getString("is_grantable")))
                        .build());
    }

    /**
     * 读列级授权。
     *
     * @param metaData 元数据入口
     * @param schema   模式名
     * @param grantee  被授权角色；{@code null} 表示不限
     * @return 权限定义列表
     */
    static List<PermissionDef> listColumnGrants(AbstractMetaData metaData, String schema, String grantee) {
        String sql = "SELECT grantee, table_name, column_name, privilege_type, is_grantable"
                + " FROM information_schema.column_privileges"
                + " WHERE table_schema = ?"
                + (grantee == null ? "" : " AND grantee = ?")
                + " ORDER BY grantee, table_name, column_name, privilege_type";
        List<Object> args = new ArrayList<>();
        args.add(schema);
        if (grantee != null) {
            args.add(grantee);
        }
        return PostgresqlMetaData.query(metaData, "列出 PostgreSQL 列级权限", sql, args, rs ->
                PermissionDef.builder()
                        .user(rs.getString("grantee"))
                        .privilegeType("COLUMN")
                        .databaseName(schema)
                        .tableName(rs.getString("table_name"))
                        .columnName(rs.getString("column_name"))
                        .privilege(rs.getString("privilege_type"))
                        .grantable("YES".equalsIgnoreCase(rs.getString("is_grantable")))
                        .build());
    }

    /**
     * 读 schema 级 {@code USAGE}/{@code CREATE} 授权。
     *
     * @param metaData 元数据入口
     * @param grantee  被授权角色；{@code null} 表示不限
     * @return 权限定义列表
     */
    static List<PermissionDef> listSchemaGrants(AbstractMetaData metaData, String grantee) {
        String sql = "SELECT grantee, object_schema, privilege_type, is_grantable"
                + " FROM information_schema.role_usage_grants"
                + " WHERE object_type = 'SCHEMA'"
                + (grantee == null ? "" : " AND grantee = ?")
                + " ORDER BY grantee, object_schema, privilege_type";
        List<Object> args = new ArrayList<>();
        if (grantee != null) {
            args.add(grantee);
        }
        return PostgresqlMetaData.query(metaData, "列出 PostgreSQL schema 级权限", sql, args, rs ->
                PermissionDef.builder()
                        .user(rs.getString("grantee"))
                        .privilegeType("SCHEMA")
                        .databaseName(rs.getString("object_schema"))
                        .privilege(rs.getString("privilege_type"))
                        .grantable("YES".equalsIgnoreCase(rs.getString("is_grantable")))
                        .build());
    }

    // ==================== 写路径 ====================

    /**
     * 生成作用域子句（schema 在执行期解析）。
     *
     * @param metaData 元数据入口
     * @param scope    作用域
     * @param target   作用域目标（table / column 快照）
     * @return {@code ON ...} 子句
     */
    static String scopeClause(AbstractMetaData metaData, Scope scope, Target target) {
        return switch (scope) {
            case DATABASE -> "ON DATABASE " + PostgresqlMetaData.quote(currentDatabase(metaData));
            case SCHEMA -> "ON SCHEMA " + PostgresqlMetaData.quote(currentSchema(metaData));
            case TABLE, COLUMN -> "ON TABLE " + PostgresqlMetaData.quote(currentSchema(metaData))
                    + "." + PostgresqlMetaData.quote(target.table());
        };
    }

    /**
     * 当前 schema；PG 的 {@code current_schema()} 是会话默认模式。
     *
     * @param metaData 元数据入口
     * @return 模式名
     */
    static String currentSchema(AbstractMetaData metaData) {
        List<String> rows = PostgresqlMetaData.query(metaData, "读取 PostgreSQL current_schema()",
                "SELECT current_schema() AS s", Wraps.list(), rs -> rs.getString("s"));
        return rows.isEmpty() || rows.get(0) == null ? "public" : rows.get(0);
    }

    /**
     * 当前库名（{@code current_database()}）。
     *
     * @param metaData 元数据入口
     * @return 库名
     */
    static String currentDatabase(AbstractMetaData metaData) {
        List<String> rows = PostgresqlMetaData.query(metaData, "读取 PostgreSQL current_database()",
                "SELECT current_database() AS d", Wraps.list(), rs -> rs.getString("d"));
        return rows.isEmpty() || rows.get(0) == null ? "postgres" : rows.get(0);
    }

    /**
     * 作用域目标快照：构建步骤时定死表/列，之后改链式状态不影响已构建的步骤。
     *
     * <p>schema 不在此快照内——它由执行期的 {@code current_schema()} 决定，
     * 见 {@link #scopeClause}。</p>
     *
     * @param table  表名（DATABASE/SCHEMA 作用域下为 null）
     * @param column 列名（仅 COLUMN 作用域非 null）
     */
    record Target(String table, String column) {
    }

    /**
     * 把列清单附加到每个权限名后（{@code SELECT, UPDATE} + {@code (c)}）。
     *
     * <p>PG 不支持 {@code GRANT SELECT, UPDATE (c)} 这种混写——{@code ALL} 也不能带列清单，
     * 因此这里对每个权限名逐个附加，并对 {@code ALL} 显式拒绝。</p>
     *
     * @param privileges 已校验的权限列表
     * @param column     列名
     * @return 带列清单的权限列表
     */
    static String applyColumns(String privileges, String column) {
        String cols = "(" + PostgresqlMetaData.quote(column) + ")";
        List<String> items = new ArrayList<>();
        for (String item : privileges.split(",")) {
            String name = item.trim();
            if ("ALL".equals(name)) {
                throw new UnsupportedOperationException(
                        "PostgreSQL 不允许对 ALL 做列级授权/回收，请显式列出权限名（如 SELECT, UPDATE）");
            }
            items.add(name + " " + cols);
        }
        return String.join(", ", items);
    }

    /**
     * 授权步骤。
     *
     * <p>静态内部类 + 全参数快照：{@code grant(...)} 现在就把作用域与目标定死，
     * 之后对 {@code MetaPermission} 再调 {@code onTable} 不会改变这条已构建的语句
     * （否则「先 grant 再 onTable」会得到一个调用方没预期的作用域）。</p>
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class GrantStep implements GrantBuilder {

        /**
         * 元数据入口。
         */
        private final AbstractMetaData metaData;

        /**
         * 目标角色。
         */
        private String grantee;

        /**
         * 已校验的权限列表。
         */
        private final String privileges;

        /**
         * 作用域。
         */
        private final Scope scope;

        /**
         * 作用域目标快照。
         */
        private final Target target;

        /**
         * 构造步骤。
         *
         * @param metaData   元数据入口
         * @param grantee    目标角色（可为 null，留待 toUser）
         * @param privileges 已校验的权限列表
         * @param scope      作用域
         * @param target     作用域目标快照
         */
        private GrantStep(AbstractMetaData metaData, String grantee, String privileges, Scope scope,
                          Target target) {
            this.metaData = metaData;
            this.grantee = grantee;
            this.privileges = privileges;
            this.scope = scope;
            this.target = target;
        }

        @Override
        public GrantBuilder toUser(String username) {
            this.grantee = PostgresqlMetaUser.requireRoleName(username);
            return this;
        }

        @Override
        public boolean execute() {
            if (grantee == null) {
                throw new IllegalStateException("必须指定 toUser() 或先调用 permission().toUser(...)");
            }
            String role = PostgresqlMetaData.quote(grantee);
            String privilegesPart = scope == Scope.COLUMN
                    ? applyColumns(privileges, target.column())
                    : privileges;
            String sql = "GRANT " + privilegesPart + " " + scopeClause(metaData, scope, target)
                    + " TO " + role;
            PostgresqlMetaData.execute(metaData, "授予 PostgreSQL 权限 " + role + " " + privileges, sql,
                    Wraps.list());
            return true;
        }
    }

    /**
     * 撤销步骤。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class RevokeStep implements RevokeBuilder {

        /**
         * 元数据入口。
         */
        private final AbstractMetaData metaData;

        /**
         * 目标角色。
         */
        private String grantee;

        /**
         * 已校验的权限列表。
         */
        private final String privileges;

        /**
         * 作用域。
         */
        private final Scope scope;

        /**
         * 作用域目标快照。
         */
        private final Target target;

        /**
         * 构造步骤。
         *
         * @param metaData   元数据入口
         * @param grantee    目标角色（可为 null，留待 fromUser）
         * @param privileges 已校验的权限列表
         * @param scope      作用域
         * @param target     作用域目标快照
         */
        private RevokeStep(AbstractMetaData metaData, String grantee, String privileges, Scope scope,
                           Target target) {
            this.metaData = metaData;
            this.grantee = grantee;
            this.privileges = privileges;
            this.scope = scope;
            this.target = target;
        }

        @Override
        public RevokeBuilder fromUser(String username) {
            this.grantee = PostgresqlMetaUser.requireRoleName(username);
            return this;
        }

        @Override
        public boolean execute() {
            if (grantee == null) {
                throw new IllegalStateException("必须指定 fromUser() 或先调用 permission().toUser(...)");
            }
            String role = PostgresqlMetaData.quote(grantee);
            String privilegesPart = scope == Scope.COLUMN
                    ? applyColumns(privileges, target.column())
                    : privileges;
            String sql = "REVOKE " + privilegesPart + " " + scopeClause(metaData, scope, target)
                    + " FROM " + role;
            PostgresqlMetaData.execute(metaData, "回收 PostgreSQL 权限 " + role + " " + privileges, sql,
                    Wraps.list());
            return true;
        }
    }
}
