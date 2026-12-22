package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.GrantBuilder;
import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.RevokeBuilder;
import com.chua.common.support.lang.datasource.meta.model.PermissionDef;
import com.chua.datasource.support.meta.AbstractMetaData;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SQL Server 的 {@link MetaPermission} 实现。
 *
 * <p>本实现把权限作用域作为语句结构的一部分处理，调用方指定的作用域会直接决定
 * {@code ON} 子句：</p>
 * <ul>
 *   <li>不调用 {@link #onTable(String)} 或 {@link #onColumn(String, String)}：
 *       {@code ON DATABASE::[当前数据库]}；</li>
 *   <li>调用 {@link #onTable(String)}：{@code ON [schema].[table]}；</li>
 *   <li>调用 {@link #onColumn(String, String)}：
 *       {@code GRANT SELECT ([column]) ON [schema].[table]}。</li>
 * </ul>
 *
 * <p><b>不能静默降级。</b>表级或列级目标一旦指定，生成语句绝不会退化为数据库级；
 * 三段式 {@code database.schema.table} 超出本接口可表达的对象作用域时会显式抛出
 * {@link UnsupportedOperationException}。作用域、目标和权限清单会在
 * {@link #grant(String)} / {@link #revoke(String)} 构建步骤时快照，构建完成后继续修改
 * 本对象的链式状态不会改变已经构建的步骤。</p>
 *
 * <p><b>读路径。</b>权限从 {@code sys.database_permissions} 读取，并联
 * {@code sys.database_principals} 获取用户名、{@code sys.objects} 获取对象名；
 * {@code minor_id} 非零时并联 {@code sys.columns} 获取列名。权限行映射为
 * {@code DATABASE / TABLE / COLUMN} 三种 {@link PermissionDef#getPrivilegeType()}，
 * 可转授属性取 {@code state_desc = 'GRANT_WITH_GRANT_OPTION'}。</p>
 *
 * <p><b>安全边界。</b>权限名使用按作用域区分的白名单校验，任何额外 SQL 片段都会整体拒绝；
 * 数据库、schema、表、列、用户及权限目标均按 SQL Server 方括号规则引用，内部 {@code ]}
 * 会加倍。读路径的用户名通过 {@link PreparedStatement} 参数绑定。</p>
 *
 * <p>本对象持有链式状态，不应在多个线程之间共享；需要并发操作时应分别从
 * {@code engine.meta().permission()} 获取实例。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class SqlServerMetaPermission implements MetaPermission {

    /**
     * SQL Server 权限元数据查询。
     *
     * <p>{@code class = 0} 表示数据库级权限；{@code class = 1} 且 {@code minor_id = 0}
     * 表示对象级权限；{@code class = 1} 且 {@code minor_id != 0} 表示列级权限。
     * 其他安全对象类别不在本接口的三级模型中，查询时明确排除。</p>
     */
    private static final String PERMISSION_QUERY = """
            SELECT DB_NAME() AS database_name,
                   pr.name AS principal_name,
                   p.[permission_name],
                   p.[state_desc],
                   p.[class] AS permission_class,
                   p.[minor_id],
                   o.name AS table_name,
                   c.name AS column_name
              FROM sys.database_permissions p
              JOIN sys.database_principals pr
                ON pr.principal_id = p.grantee_principal_id
              LEFT JOIN sys.objects o
                ON p.[class] = 1
               AND o.object_id = p.major_id
              LEFT JOIN sys.columns c
                ON p.[class] = 1
               AND p.[minor_id] <> 0
               AND c.object_id = p.major_id
               AND c.column_id = p.[minor_id]
             WHERE p.[state_desc] IN ('GRANT', 'GRANT_WITH_GRANT_OPTION')
               AND (p.[class] = 0
                    OR (p.[class] = 1 AND o.object_id IS NOT NULL))
            """;

    /**
     * 表及其他对象级 SQL Server 权限白名单。
     */
    private static final Set<String> TABLE_PRIVILEGES = Set.of(
            "ALTER",
            "CONTROL",
            "DELETE",
            "EXECUTE",
            "INSERT",
            "RECEIVE",
            "REFERENCES",
            "SELECT",
            "SEND",
            "TAKE OWNERSHIP",
            "UPDATE",
            "VIEW CHANGE TRACKING",
            "VIEW DEFINITION");

    /**
     * 列级 SQL Server 权限白名单。
     *
     * <p>SQL Server 的列权限只接受这四个关键字；其他对象权限不能附加列清单。</p>
     */
    private static final Set<String> COLUMN_PRIVILEGES = Set.of(
            "INSERT",
            "REFERENCES",
            "SELECT",
            "UPDATE");

    /**
     * 数据库级 SQL Server 权限白名单。
     */
    private static final Set<String> DATABASE_PRIVILEGES = Set.of(
            "ALTER",
            "ALTER ANY APPLICATION ROLE",
            "ALTER ANY ASSEMBLY",
            "ALTER ANY ASYMMETRIC KEY",
            "ALTER ANY CERTIFICATE",
            "ALTER ANY CONTRACT",
            "ALTER ANY DATABASE EVENT NOTIFICATION",
            "ALTER ANY DATABASE SCOPED CONFIGURATION",
            "ALTER ANY FULLTEXT CATALOG",
            "ALTER ANY MASK",
            "ALTER ANY MESSAGE TYPE",
            "ALTER ANY REMOTE SERVICE BINDING",
            "ALTER ANY ROLE",
            "ALTER ANY ROUTE",
            "ALTER ANY SECURITY POLICY",
            "ALTER ANY SERVICE",
            "ALTER ANY SYMMETRIC KEY",
            "ALTER ANY USER",
            "AUTHENTICATE",
            "BACKUP DATABASE",
            "BACKUP LOG",
            "CHECKPOINT",
            "CONNECT",
            "CONNECT REPLICATION",
            "CONTROL",
            "CREATE AGGREGATE",
            "CREATE ASSEMBLY",
            "CREATE ASYMMETRIC KEY",
            "CREATE CERTIFICATE",
            "CREATE CONTRACT",
            "CREATE DATABASE DDL EVENT NOTIFICATION",
            "CREATE DEFAULT",
            "CREATE FULLTEXT CATALOG",
            "CREATE FUNCTION",
            "CREATE MESSAGE TYPE",
            "CREATE PROCEDURE",
            "CREATE QUEUE",
            "CREATE RULE",
            "CREATE SCHEMA",
            "CREATE SEQUENCE",
            "CREATE SERVICE",
            "CREATE SYMMETRIC KEY",
            "CREATE SYNONYM",
            "CREATE TABLE",
            "CREATE TYPE",
            "CREATE VIEW",
            "CREATE XML SCHEMA COLLECTION",
            "KILL DATABASE CONNECTION",
            "SELECT ALL USER SECURABLES",
            "SHOWPLAN",
            "TAKE OWNERSHIP",
            "UNMASK",
            "VIEW ANY COLUMN ENCRYPTION KEY DEFINITION",
            "VIEW ANY COLUMN MASTER KEY DEFINITION",
            "VIEW ANY DEFINITION",
            "VIEW DATABASE PERFORMANCE STATE",
            "VIEW DATABASE SECURITY AUDIT",
            "VIEW DATABASE STATE",
            "VIEW DEFINITION");

    /**
     * 元数据入口，用于从默认数据源获取连接。
     */
    private final AbstractMetaData metaData;

    /**
     * 链式状态下一次授权的目标用户；{@code null} 表示尚未指定。
     */
    private String user;

    /**
     * 链式状态下一次授权的目标表；{@code null} 表示尚未指定对象。
     */
    private String table;

    /**
     * 链式状态下一次授权的目标列；{@code null} 表示对象级或数据库级。
     */
    private String column;

    /**
     * 构造 SQL Server 权限元数据操作对象。
     *
     * @param metaData SQL Server 元数据入口
     * @throws IllegalArgumentException {@code metaData} 为 {@code null}
     */
    public SqlServerMetaPermission(AbstractMetaData metaData) {
        if (metaData == null) {
            throw new IllegalArgumentException("metaData 不能为 null");
        }
        this.metaData = metaData;
    }

    /**
     * 列出当前数据库内可直接读取的数据库级、对象级和列级授权。
     *
     * @return 权限定义列表，永不为 {@code null}
     * @throws IllegalStateException 默认数据源缺失或查询失败
     */
    @Override
    public List<PermissionDef> list() {
        return readPermissions(null);
    }

    /**
     * 列出指定数据库用户被直接授予的权限。
     *
     * @param username 数据库用户名
     * @return 权限定义列表，永不为 {@code null}
     * @throws IllegalArgumentException 用户名为空或含控制字符
     * @throws IllegalStateException    默认数据源缺失或查询失败
     */
    @Override
    public List<PermissionDef> listByUser(String username) {
        return readPermissions(checkPrincipalName(username));
    }

    /**
     * 指定后续授权或回收的目标用户。
     *
     * @param username 数据库用户名
     * @return 当前实例
     * @throws IllegalArgumentException 用户名为空或含控制字符
     */
    @Override
    public MetaPermission toUser(String username) {
        this.user = checkPrincipalName(username);
        return this;
    }

    /**
     * 指定对象级授权目标。
     *
     * <p>简单名称在执行期使用会话默认 schema；如果名称写成 {@code schema.table}，
     * 则使用其中显式指定的 schema。三段式跨库名称会显式拒绝。</p>
     *
     * @param tableName 表名或 {@code schema.table}
     * @return 当前实例
     * @throws IllegalArgumentException 表名为空或含空限定段
     * @throws UnsupportedOperationException 指定了三段式跨库对象作用域
     */
    @Override
    public MetaPermission onTable(String tableName) {
        this.table = checkObjectName(tableName);
        this.column = null;
        return this;
    }

    /**
     * 指定列级授权目标。
     *
     * <p>生成的权限会写成 {@code SELECT ([column]) ON [schema].[table]}。列权限不能使用
     * {@code ALL}，因为 SQL Server 不支持这种组合。</p>
     *
     * @param tableName  表名或 {@code schema.table}
     * @param columnName 列名
     * @return 当前实例
     * @throws IllegalArgumentException 表名或列名为空、含控制字符或表名含空限定段
     * @throws UnsupportedOperationException 指定了三段式跨库对象作用域
     */
    @Override
    public MetaPermission onColumn(String tableName, String columnName) {
        this.table = checkObjectName(tableName);
        quoteIdentifier(columnName, "列名");
        this.column = columnName;
        return this;
    }

    /**
     * 构建授权步骤。
     *
     * <p>调用本方法时立即快照作用域、表、列、权限清单和当时的目标用户。之后修改本对象的
     * {@code onTable/onColumn/toUser} 不会改变已经返回的步骤；步骤自身的 {@code toUser}
     * 仍可覆盖授权用户。</p>
     *
     * @param privileges 逗号分隔的权限名
     * @return 授权步骤
     * @throws IllegalArgumentException 权限名不在当前作用域白名单内
     * @throws UnsupportedOperationException 列级作用域使用了 {@code ALL}
     */
    @Override
    public GrantBuilder grant(String privileges) {
        return new GrantStep(metaData, plan(privileges));
    }

    /**
     * 构建回收步骤。
     *
     * <p>调用本方法时立即快照作用域、表、列、权限清单和当时的目标用户。之后修改本对象的
     * 链式状态不会改变已经返回的步骤；步骤自身的 {@code fromUser} 仍可覆盖回收用户。</p>
     *
     * @param privileges 逗号分隔的权限名
     * @return 回收步骤
     * @throws IllegalArgumentException 权限名不在当前作用域白名单内
     * @throws UnsupportedOperationException 列级作用域使用了 {@code ALL}
     */
    @Override
    public RevokeBuilder revoke(String privileges) {
        return new RevokeStep(metaData, plan(privileges));
    }

    /**
     * 计算当前链式状态对应的作用域。
     *
     * @return 当前作用域；未指定表或列时为 {@link Scope#DATABASE}
     */
    Scope currentScope() {
        return scopeOf(table, column);
    }

    /**
     * 根据目标的空缺情况确定作用域。
     *
     * <p>该纯函数是作用域选择的唯一入口：列非空时为列级，仅有表时为对象级，
     * 两者都为空时才是数据库级。另加的目标组合（只有列、或列级缺少表）显式拒绝，
     * 防止后续改链式状态时把对象授权静默降级为数据库授权。</p>
     *
     * @param table  表名，可为 {@code null}
     * @param column 列名，可为 {@code null}
     * @return 作用域
     * @throws UnsupportedOperationException 只指定列而没有表等非法组合
     */
    static Scope scopeOf(String table, String column) {
        if (column != null) {
            if (table == null) {
                throw new UnsupportedOperationException("COLUMN 作用域必须同时指定表和列");
            }
            return Scope.COLUMN;
        }
        if (table != null) {
            return Scope.TABLE;
        }
        return Scope.DATABASE;
    }

    /**
     * 构建不可变的语句计划快照。
     *
     * <p>该入口保持包级可见，便于同包门户测试直接验证“构建后修改链式状态不影响已构建步骤”。
     * 生产调用经 {@link #grant(String)} / {@link #revoke(String)} 使用同一逻辑。</p>
     *
     * @param privileges 权限列表
     * @return 不可变计划
     * @throws IllegalArgumentException 权限名非法
     * @throws UnsupportedOperationException 当前作用域不支持该权限组合
     */
    StatementPlan plan(String privileges) {
        Scope scope = currentScope();
        Target target = new Target(table, column);
        String checked = validatePrivileges(privileges, scope);
        if (scope == Scope.COLUMN) {
            // 提前验证列级权限可附加列清单，避免直到 execute 才暴露非法 ALL。
            applyColumns(checked, column);
        }
        return new StatementPlan(scope, target, checked, user);
    }

    /**
     * 读取权限定义。
     *
     * @param grantee 用户名；{@code null} 表示读取全部
     * @return 权限定义列表
     */
    private List<PermissionDef> readPermissions(String grantee) {
        String sql = PERMISSION_QUERY + (grantee == null ? "" : " AND pr.name = ?")
                + " ORDER BY pr.name, p.[class], p.[minor_id], p.[permission_name]";
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            if (grantee != null) {
                statement.setString(1, grantee);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                List<PermissionDef> result = new ArrayList<>();
                while (resultSet.next()) {
                    PermissionDef definition = mapPermission(resultSet);
                    if (definition != null) {
                        result.add(definition);
                    }
                }
                return result;
            }
        } catch (SQLException | IllegalStateException e) {
            throw new IllegalStateException("列出 SQL Server 权限失败", e);
        }
    }

    /**
     * 把系统权限行映射为本模块的权限模型。
     *
     * @param resultSet 已定位到当前行的结果集
     * @return 权限定义；不属于 DATABASE/TABLE/COLUMN 三级模型时返回 {@code null}
     * @throws SQLException 读取列失败
     */
    private static PermissionDef mapPermission(ResultSet resultSet) throws SQLException {
        int permissionClass = resultSet.getInt("permission_class");
        int minorId = resultSet.getInt("minor_id");
        String tableName = resultSet.getString("table_name");
        String columnName = resultSet.getString("column_name");
        String privilegeType;
        if (permissionClass == 0) {
            privilegeType = "DATABASE";
        } else if (permissionClass == 1 && minorId == 0) {
            privilegeType = "TABLE";
        } else if (permissionClass == 1 && minorId != 0 && columnName != null) {
            privilegeType = "COLUMN";
        } else {
            return null;
        }
        return PermissionDef.builder()
                .user(resultSet.getString("principal_name"))
                .privilegeType(privilegeType)
                .databaseName(resultSet.getString("database_name"))
                .tableName(tableName)
                .columnName(columnName)
                .privilege(resultSet.getString("permission_name"))
                .grantable("GRANT_WITH_GRANT_OPTION".equalsIgnoreCase(
                        resultSet.getString("state_desc")))
                .build();
    }

    /**
     * 获取默认 JDBC 数据源的连接。
     *
     * @return JDBC 连接，调用方负责关闭
     * @throws SQLException 数据源连接失败
     */
    private Connection connection() throws SQLException {
        Engine engine = metaData.getEngine();
        if (engine == null) {
            throw new IllegalStateException("默认引擎未配置，无法操作 SQL Server 权限");
        }
        EngineDataSource<?> engineDataSource = engine.getDataSource(engine.getDefaultDataSourceName());
        if (engineDataSource == null || !(engineDataSource.getSource() instanceof DataSource dataSource)) {
            throw new IllegalStateException("默认数据源未配置或不是 JDBC DataSource，无法操作 SQL Server 权限");
        }
        return dataSource.getConnection();
    }

    /**
     * 在当前会话读取数据库名和默认 schema。
     *
     * @param connection JDBC 连接
     * @return 会话目标信息
     * @throws SQLException 查询失败
     */
    static SessionInfo sessionInfo(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT DB_NAME(), SCHEMA_NAME()")) {
            if (!resultSet.next()) {
                throw new IllegalStateException("SQL Server 未返回当前数据库和 schema");
            }
            String database = resultSet.getString(1);
            if (database == null || database.isBlank()) {
                throw new IllegalStateException("SQL Server 当前数据库名为空");
            }
            String schema = resultSet.getString(2);
            return new SessionInfo(database, schema == null || schema.isBlank() ? "dbo" : schema);
        }
    }

    /**
     * 执行授权或回收语句。
     *
     * @param metaData 元数据入口
     * @param plan     构建时快照的语句计划
     * @param principal 目标用户
     * @param grant    {@code true} 表示 GRANT，{@code false} 表示 REVOKE
     * @return 执行成功返回 {@code true}
     */
    static boolean executeStatement(AbstractMetaData metaData, StatementPlan plan, String principal, boolean grant) {
        if (principal == null || principal.isBlank()) {
            throw new IllegalStateException(grant ? "必须指定 toUser()" : "未指定 fromUser()");
        }
        String checkedPrincipal = checkPrincipalName(principal);
        try (Connection connection = dataSource(metaData).getConnection()) {
            SessionInfo info = sessionInfo(connection);
            String sql = grant
                    ? grantStatement(plan.scope(), plan.target(), plan.privileges(),
                    info.database(), info.schema(), checkedPrincipal)
                    : revokeStatement(plan.scope(), plan.target(), plan.privileges(),
                    info.database(), info.schema(), checkedPrincipal);
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            return true;
        } catch (SQLException | IllegalStateException e) {
            throw new IllegalStateException((grant ? "授予" : "回收")
                    + " SQL Server 权限失败: " + checkedPrincipal, e);
        }
    }

    /**
     * 从元数据入口解析默认 JDBC 数据源。
     *
     * @param metaData 元数据入口
     * @return JDBC 数据源
     */
    private static DataSource dataSource(AbstractMetaData metaData) {
        Engine engine = metaData.getEngine();
        if (engine == null) {
            throw new IllegalStateException("默认引擎未配置，无法操作 SQL Server 权限");
        }
        EngineDataSource<?> engineDataSource = engine.getDataSource(engine.getDefaultDataSourceName());
        if (engineDataSource == null || !(engineDataSource.getSource() instanceof DataSource dataSource)) {
            throw new IllegalStateException("默认数据源未配置或不是 JDBC DataSource，无法操作 SQL Server 权限");
        }
        return dataSource;
    }

    /**
     * 按作用域校验并规范化权限列表。
     *
     * <p>权限项必须与白名单完整匹配；由于白名单之外没有通配匹配，任何
     * {@code "SELECT ON ... TO ..."} 形式的尾巴都会整体拒绝。重复项去重但保持顺序。</p>
     *
     * @param privileges 逗号分隔的权限列表
     * @param scope      作用域
     * @return 以逗号加空格连接的规范化权限列表
     * @throws IllegalArgumentException 权限列表为空、含空项或含非白名单权限
     * @throws UnsupportedOperationException 作用域为空或列级权限使用 {@code ALL}
     */
    static String validatePrivileges(String privileges, Scope scope) {
        Scope checkedScope = requireScope(scope);
        if (privileges == null || privileges.isBlank()) {
            throw new IllegalArgumentException("权限列表不能为空");
        }
        Set<String> allowed = switch (checkedScope) {
            case DATABASE -> DATABASE_PRIVILEGES;
            case TABLE -> TABLE_PRIVILEGES;
            case COLUMN -> COLUMN_PRIVILEGES;
        };
        LinkedHashSet<String> checked = new LinkedHashSet<>();
        for (String raw : privileges.split(",", -1)) {
            String item = normalizePrivilege(raw);
            if (item.isEmpty()) {
                throw new IllegalArgumentException("权限列表含空项");
            }
            if ("ALL".equals(item) || "ALL PRIVILEGES".equals(item)) {
                if (checkedScope == Scope.COLUMN) {
                    throw new UnsupportedOperationException(
                            "SQL Server 不允许列级 ALL 权限，请显式列出 SELECT、INSERT、UPDATE 或 REFERENCES");
                }
                checked.add("ALL");
                continue;
            }
            if (!allowed.contains(item)) {
                throw new IllegalArgumentException(
                        "作用域 " + checkedScope + " 不接受权限名: " + item);
            }
            checked.add(item);
        }
        return String.join(", ", checked);
    }

    /**
     * 规范化单个权限名。
     *
     * @param raw 原始权限名
     * @return 去首尾空白、折叠连续空白并转大写的权限名
     * @throws IllegalArgumentException 权限名含控制字符
     */
    private static String normalizePrivilege(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("权限列表含空项");
        }
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isISOControl(raw.charAt(i))) {
                throw new IllegalArgumentException("权限名含非法控制字符");
            }
        }
        return raw.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /**
     * 给每个权限名附加同一个列清单。
     *
     * <p>SQL Server 的列权限语法是每个权限各带一个列清单，例如
     * {@code SELECT ([salary]), UPDATE ([salary])}，不能只把列清单追加到整串末尾。</p>
     *
     * @param privileges 已校验、逗号分隔的权限列表
     * @param column     列名
     * @return 每个权限项都带列清单的权限片段
     * @throws UnsupportedOperationException 权限列表含 {@code ALL}
     */
    static String applyColumns(String privileges, String column) {
        String quotedColumn = quoteIdentifier(column, "列名");
        List<String> result = new ArrayList<>();
        for (String raw : privileges.split(",")) {
            String item = raw.trim();
            if ("ALL".equals(item)) {
                throw new UnsupportedOperationException(
                        "SQL Server 不允许列级 ALL 权限，请显式列出 SELECT、INSERT、UPDATE 或 REFERENCES");
            }
            result.add(item + " (" + quotedColumn + ")");
        }
        return String.join(", ", result);
    }

    /**
     * 生成 {@code ON} 之后的作用域目标。
     *
     * @param scope    作用域
     * @param database 当前数据库名
     * @param schema   当前默认 schema
     * @param target   目标快照
     * @return {@code DATABASE::[db]} 或 {@code [schema].[table]}
     * @throws UnsupportedOperationException 作用域与目标快照不一致
     */
    static String objectClause(Scope scope, String database, String schema, Target target) {
        Scope checkedScope = requireScope(scope);
        if (target == null) {
            throw new UnsupportedOperationException("SQL Server 权限作用域缺少目标快照");
        }
        return switch (checkedScope) {
            case DATABASE -> {
                if (target.table() != null || target.column() != null) {
                    throw new UnsupportedOperationException("DATABASE 作用域不能携带表或列目标");
                }
                yield "DATABASE::" + quoteIdentifier(database, "数据库名");
            }
            case TABLE -> {
                if (target.table() == null || target.column() != null) {
                    throw new UnsupportedOperationException("TABLE 作用域必须且只能携带表目标");
                }
                yield tableClause(schema, target.table());
            }
            case COLUMN -> {
                if (target.table() == null || target.column() == null) {
                    throw new UnsupportedOperationException("COLUMN 作用域必须同时携带表和列目标");
                }
                yield tableClause(schema, target.table());
            }
        };
    }

    /**
     * 生成完整的 SQL Server 授权语句。
     *
     * @param scope     作用域
     * @param target    目标快照
     * @param privileges 权限列表
     * @param database  当前数据库名
     * @param schema    当前默认 schema
     * @param principal 目标用户
     * @return 完整 {@code GRANT} 语句
     */
    static String grantStatement(Scope scope, Target target, String privileges,
                                 String database, String schema, String principal) {
        Scope checkedScope = requireScope(scope);
        String checkedPrivileges = validatePrivileges(privileges, checkedScope);
        String privilegePart = checkedScope == Scope.COLUMN
                ? applyColumns(checkedPrivileges, target.column())
                : checkedPrivileges;
        return "GRANT " + privilegePart + " ON " + objectClause(checkedScope, database, schema, target)
                + " TO " + quoteIdentifier(checkPrincipalName(principal), "用户名");
    }

    /**
     * 生成完整的 SQL Server 回收语句。
     *
     * @param scope     作用域
     * @param target    目标快照
     * @param privileges 权限列表
     * @param database  当前数据库名
     * @param schema    当前默认 schema
     * @param principal 目标用户
     * @return 完整 {@code REVOKE} 语句
     */
    static String revokeStatement(Scope scope, Target target, String privileges,
                                  String database, String schema, String principal) {
        Scope checkedScope = requireScope(scope);
        String checkedPrivileges = validatePrivileges(privileges, checkedScope);
        String privilegePart = checkedScope == Scope.COLUMN
                ? applyColumns(checkedPrivileges, target.column())
                : checkedPrivileges;
        return "REVOKE " + privilegePart + " ON " + objectClause(checkedScope, database, schema, target)
                + " FROM " + quoteIdentifier(checkPrincipalName(principal), "用户名");
    }

    /**
     * 生成对象目标 {@code [schema].[table]}。
     *
     * @param defaultSchema 会话默认 schema
     * @param table         表名，支持一段 {@code schema.table}
     * @return 方括号引用的对象名
     * @throws UnsupportedOperationException 表名超过两段
     * @throws IllegalArgumentException      表名或 schema 段为空
     */
    private static String tableClause(String defaultSchema, String table) {
        int firstDot = table.indexOf('.');
        if (firstDot < 0) {
            String schema = defaultSchema == null || defaultSchema.isBlank() ? "dbo" : defaultSchema;
            return quoteIdentifier(schema, "schema 名") + "." + quoteIdentifier(table, "表名");
        }
        if (table.indexOf('.', firstDot + 1) >= 0) {
            throw new UnsupportedOperationException(
                    "SQL Server MetaPermission 不支持 database.schema.table 三段式跨库对象作用域");
        }
        String schema = table.substring(0, firstDot);
        String object = table.substring(firstDot + 1);
        if (schema.isBlank() || object.isBlank()) {
            throw new IllegalArgumentException("表名不能包含空 schema 段或空对象段: " + table);
        }
        return quoteIdentifier(schema, "schema 名") + "." + quoteIdentifier(object, "表名");
    }

    /**
     * 校验对象名形态。
     *
     * @param tableName 表名
     * @return 原对象名
     * @throws UnsupportedOperationException 三段式跨库对象作用域
     */
    private static String checkObjectName(String tableName) {
        quoteIdentifier(tableName, "表名");
        int firstDot = tableName.indexOf('.');
        if (firstDot >= 0) {
            if (tableName.indexOf('.', firstDot + 1) >= 0) {
                throw new UnsupportedOperationException(
                        "SQL Server MetaPermission 不支持 database.schema.table 三段式跨库对象作用域");
            }
            if (firstDot == 0 || firstDot == tableName.length() - 1) {
                throw new IllegalArgumentException("表名不能包含空 schema 段或空对象段: " + tableName);
            }
        }
        return tableName;
    }

    /**
     * 校验用户名基本形态；SQL 引用阶段仍会转义方括号。
     *
     * @param principal 用户名
     * @return 原用户名
     */
    private static String checkPrincipalName(String principal) {
        quoteIdentifier(principal, "用户名");
        return principal;
    }

    /**
     * 按 SQL Server 规则引用标识符，内部右方括号加倍。
     *
     * @param name  标识符
     * @param label 参数用途
     * @return {@code [name]} 形式的标识符
     */
    static String quoteIdentifier(String name, String label) {
        // SqlName.escape 负责空值与控制字符校验，但引用符两侧同形；
        // SQL Server 需要非对称的 "[...]"，因此取出已加倍的内容后补方括号。
        String escaped = SqlName.escape(name, ']', label);
        return "[" + escaped.substring(1, escaped.length() - 1) + "]";
    }

    /**
     * 校验作用域非空。
     *
     * @param scope 作用域
     * @return 原作用域
     * @throws UnsupportedOperationException 作用域为空
     */
    private static Scope requireScope(Scope scope) {
        if (scope == null) {
            throw new UnsupportedOperationException("SQL Server 权限作用域不能为空");
        }
        return scope;
    }

    /**
     * SQL Server 权限作用域。
     */
    enum Scope {

        /**
         * 数据库级权限，目标为 {@code DATABASE::[db]}。
         */
        DATABASE,

        /**
         * 对象级权限，目标为 {@code [schema].[table]}。
         */
        TABLE,

        /**
         * 列级权限，目标同上，并在每个权限名后附加列清单。
         */
        COLUMN
    }

    /**
     * 构建时的作用域目标快照。
     *
     * @param table  表名；数据库级作用域为 {@code null}
     * @param column 列名；非列级作用域为 {@code null}
     */
    record Target(String table, String column) {
    }

    /**
     * 构建时定死的完整语句计划。
     *
     * @param scope      作用域
     * @param target     目标快照
     * @param privileges 已规范化权限列表
     * @param user       构建时的目标用户，可为 {@code null}
     */
    record StatementPlan(Scope scope, Target target, String privileges, String user) {
    }

    /**
     * SQL Server 当前会话目标。
     *
     * @param database 当前数据库名
     * @param schema   当前用户默认 schema
     */
    record SessionInfo(String database, String schema) {
    }

    /**
     * 授权步骤。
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
         * 构建时定死的语句计划。
         */
        private final StatementPlan plan;

        /**
         * 本次授权用户；可在步骤上通过 {@link #toUser(String)} 覆盖。
         */
        private String user;

        /**
         * 构造授权步骤。
         *
         * @param metaData 元数据入口
         * @param plan     语句计划快照
         */
        private GrantStep(AbstractMetaData metaData, StatementPlan plan) {
            this.metaData = metaData;
            this.plan = plan;
            this.user = plan.user();
        }

        /**
         * 覆盖本次授权用户，不改变计划中的作用域与目标。
         *
         * @param username 用户名
         * @return 当前步骤
         */
        @Override
        public GrantBuilder toUser(String username) {
            this.user = checkPrincipalName(username);
            return this;
        }

        /**
         * 执行授权。
         *
         * @return 执行成功返回 {@code true}
         */
        @Override
        public boolean execute() {
            return executeStatement(metaData, plan, user, true);
        }
    }

    /**
     * 回收步骤。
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
         * 构建时定死的语句计划。
         */
        private final StatementPlan plan;

        /**
         * 本次回收用户；可在步骤上通过 {@link #fromUser(String)} 覆盖。
         */
        private String user;

        /**
         * 构造回收步骤。
         *
         * @param metaData 元数据入口
         * @param plan     语句计划快照
         */
        private RevokeStep(AbstractMetaData metaData, StatementPlan plan) {
            this.metaData = metaData;
            this.plan = plan;
            this.user = plan.user();
        }

        /**
         * 覆盖本次回收用户，不改变计划中的作用域与目标。
         *
         * @param username 用户名
         * @return 当前步骤
         */
        @Override
        public RevokeBuilder fromUser(String username) {
            this.user = checkPrincipalName(username);
            return this;
        }

        /**
         * 执行回收。
         *
         * @return 执行成功返回 {@code true}
         */
        @Override
        public boolean execute() {
            return executeStatement(metaData, plan, user, false);
        }
    }
}
