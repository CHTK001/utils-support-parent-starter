package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.UserAlterBuilder;
import com.chua.common.support.lang.datasource.meta.UserCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.UserDef;
import com.chua.datasource.support.meta.AbstractMetaData;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SQL Server 的 {@link MetaUser} 实现。
 *
 * <p>SQL Server 的账号分为两个层次：服务器级登录名存放于 {@code sys.server_principals}，
 * 负责身份认证；数据库用户存放于 {@code sys.database_principals}，负责数据库内授权。
 * {@link MetaUser} 挂在库级 {@code MetaData} 上，因此 {@link #list()} 返回数据库用户，
 * 不会把服务器登录名误当成库内用户。</p>
 *
 * <p><b>列表口径</b>：只返回 SQL 用户、Windows 用户、Windows 组、外部用户和外部组，
 * 对应 {@code sys.database_principals.type} 的 {@code S/U/G/E/X}。数据库角色
 * {@code R}、应用程序角色 {@code A}、证书映射主体 {@code C}、非对称密钥映射主体
 * {@code K} 不属于登录名映射用户，固定服务器角色和固定数据库角色也不会混入。
 * {@code dbo}、{@code guest}、{@code sys}、{@code INFORMATION_SCHEMA} 和 {@code public}
 * 是系统主体，同样排除。</p>
 *
 * <p><b>锁定口径</b>：SQL Server 的数据库用户自身没有 {@code is_disabled} 属性，
 * 因此列表查询按 SID 左连接 {@code sys.server_principals}，把关联登录名的
 * {@code is_disabled} 映射到 {@link UserDef#isLocked()}。包含数据库用户或没有可见登录名
 * 的用户没有对应登录名，此时保持 {@code false}。若当前账号无权访问服务器主体目录，
 * 列表会退化为不连接服务器目录的查询，并同样把锁定状态保持为 {@code false}；不会猜测或伪造。</p>
 *
 * <p><b>主机口径</b>：SQL Server 用户不绑定来源主机，{@link UserDef#getHost()} 恒为
 * {@code null}；{@link UserCreateBuilder#withHost(String)} 与
 * {@link UserAlterBuilder#withHost(String)} 明确忽略该参数。</p>
 *
 * <p><b>DDL 参数口径</b>：标识符不能直接通过 JDBC 参数占位符绑定，因此用户名先经长度与字符集白名单校验，
 * 再用 SQL Server 方括号引用。T-SQL 的 {@code CREATE LOGIN ... PASSWORD = '<字面量>'} 与
 * {@code ALTER LOGIN ... PASSWORD = '<字面量>'} 语法要求口令最终是字符串常量，不能直接写成
 * {@code ?} 参数；本实现改用 {@code sp_executesql}，用户名和口令都绑定到外层
 * {@link PreparedStatement}，再由 T-SQL 的 {@code QUOTENAME(..., '''')} 完成单引号加倍转义并生成
 * 内部 DDL。Java 侧不拼接口令，异常消息也只报告失败步骤，不回显口令。</p>
 *
 * <p><b>两步事务</b>：{@link #create(String)} 在同一 JDBC 连接、同一显式事务中先切换到
 * {@code master} 执行 {@code CREATE LOGIN}，再切回目标库执行 {@code CREATE USER ... FOR LOGIN}。
 * 任一步失败都会回滚整个事务，避免只留下服务器登录名或只留下数据库用户。
 * {@link #drop(String)} 同样在目标库先删数据库用户，再切换到 {@code master} 删除登录名；
 * 第二步因其他数据库引用或服务器级依赖失败时回滚第一步。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class SqlServerMetaUser implements MetaUser {

    /**
     * SQL Server 标识符的最大长度，与 {@code sysname} 一致。
     */
    private static final int MAX_IDENTIFIER_LENGTH = 128;

    /**
     * SQL Server SQL 登录名的口令长度上限。
     */
    private static final int MAX_PASSWORD_LENGTH = 128;

    /**
     * 数据库用户和 SQL 登录名共同接受的标识符形态。
     *
     * <p>采用保守白名单，拒绝空白、引号、方括号、分号、注释符和控制字符；方括号由实现统一
     * 添加。Windows 登录名可以含反斜杠，但本契约先用同一名称创建 SQL 登录名，
     * 因此这里只覆盖 SQL 登录名可安全直接使用的常见形态。</p>
     */
    private static final Pattern PRINCIPAL_PATTERN =
            Pattern.compile("[A-Za-z0-9_.@$-]{1,128}");

    /**
     * 用于切换数据库上下文的数据库名形态。
     *
     * <p>来自真实连接的数据库名可以包含空白、连字符等常规字符。这里仍拒绝方括号、单引号、
     * 分号、注释分隔符、反斜杠、控制字符和 Unicode 格式控制字符，然后由方括号统一引用。</p>
     */
    private static final Pattern CATALOG_PATTERN =
            Pattern.compile("[\\p{L}\\p{N} _.:@$#=+\\-]{1,128}");

    /**
     * 不能作为普通数据库用户创建的系统主体名。
     */
    private static final Set<String> RESERVED_USERNAMES =
            Set.of("dbo", "guest", "sys", "information_schema", "public", "sa");

    /**
     * 带登录名禁用状态的数据库用户查询。
     */
    private static final String LIST_SQL = "SELECT dp.name AS principal_name, sp.is_disabled"
            + " FROM sys.database_principals dp"
            + " LEFT JOIN sys.server_principals sp ON sp.sid = dp.sid"
            + " WHERE dp.type IN ('S', 'U', 'G', 'E', 'X')"
            + " AND dp.principal_id > 4"
            + " AND dp.name NOT IN ('dbo', 'guest', 'sys', 'INFORMATION_SCHEMA', 'public')"
            + " ORDER BY dp.name";

    /**
     * 无法读取服务器主体目录时使用的降级查询。
     */
    private static final String LIST_WITHOUT_LOGIN_SQL = "SELECT dp.name AS principal_name"
            + " FROM sys.database_principals dp"
            + " WHERE dp.type IN ('S', 'U', 'G', 'E', 'X')"
            + " AND dp.principal_id > 4"
            + " AND dp.name NOT IN ('dbo', 'guest', 'sys', 'INFORMATION_SCHEMA', 'public')"
            + " ORDER BY dp.name";

    /**
     * 元数据入口，提供默认 JDBC 数据源。
     */
    private final AbstractMetaData metaData;

    /**
     * 构造 SQL Server 用户元数据。
     *
     * @param metaData SQL Server 元数据入口
     * @throws IllegalArgumentException 元数据入口为 {@code null}
     */
    public SqlServerMetaUser(AbstractMetaData metaData) {
        if (metaData == null) {
            throw new IllegalArgumentException("元数据入口不能为空");
        }
        this.metaData = metaData;
    }

    /**
     * 列出当前数据库中的普通用户主体。
     *
     * <p>查询优先关联 {@code sys.server_principals} 以读取登录名禁用状态。SQL Server 的目录视图
     * 通常只隐藏无权限的主体而不是直接拒绝查询；若部署环境确实因权限错误拒绝服务器目录，
     * 则退化为仅查询数据库用户并把锁定状态保持为 {@code false}。</p>
     *
     * @return 数据库用户定义列表，永不为 {@code null}
     * @throws IllegalStateException 获取连接或查询数据库用户失败
     */
    @Override
    public List<UserDef> list() {
        try {
            return query(metaData, "列出 SQL Server 数据库用户", LIST_SQL, rs -> UserDef.builder()
                    .user(rs.getString("principal_name"))
                    .host(null)
                    .authenticationPlugin(null)
                    // BIT 的 NULL（没有可见登录名）由 JDBC 归一为 false
                    .locked(rs.getBoolean("is_disabled"))
                    .expireDate(null)
                    .passwordLastChanged(null)
                    .build());
        } catch (IllegalStateException e) {
            if (!isPermissionDenied(e)) {
                throw e;
            }
            return query(metaData, "列出 SQL Server 数据库用户（无权读取登录名状态）",
                    LIST_WITHOUT_LOGIN_SQL, rs -> UserDef.builder()
                            .user(rs.getString("principal_name"))
                            .host(null)
                            .authenticationPlugin(null)
                            .locked(false)
                            .expireDate(null)
                            .passwordLastChanged(null)
                            .build());
        }
    }

    /**
     * 构造创建数据库用户的两步操作。
     *
     * <p>{@code username} 同时作为 SQL 登录名和当前数据库中的用户名。执行时必须先设置口令；
     * 创建过程会在同一连接和事务中先切换到 {@code master} 建登录名，再切回目标库建用户。</p>
     *
     * @param username SQL 登录名及数据库用户名
     * @return 创建用户构建器
     * @throws IllegalArgumentException 用户名为空、超长、含非法字符或属于系统主体
     */
    @Override
    public UserCreateBuilder create(String username) {
        return new CreateStep(metaData, requireUsername(username));
    }

    /**
     * 构造修改登录名口令的操作。
     *
     * <p>数据库用户自身没有口令；{@code withPassword} 修改的是与用户同名的服务器登录名。</p>
     *
     * @param username 与数据库用户同名的 SQL 登录名
     * @return 修改用户构建器
     * @throws IllegalArgumentException 用户名为空、超长、含非法字符或属于系统主体
     */
    @Override
    public UserAlterBuilder alter(String username) {
        return new AlterStep(metaData, requireUsername(username));
    }

    /**
     * 先删除当前数据库用户，再删除同名服务器登录名。
     *
     * <p>两步在同一连接和显式事务中执行。任一步失败都会回滚并抛出带步骤名的异常；
     * 删除不存在的对象不会伪装成成功。</p>
     *
     * @param username 与数据库用户同名的 SQL 登录名
     * @return 两步均成功时返回 {@code true}
     * @throws IllegalArgumentException 用户名为空、超长、含非法字符或属于系统主体
     * @throws IllegalStateException    获取连接、删除数据库用户、删除登录名或提交事务失败
     */
    @Override
    public boolean drop(String username) {
        String user = requireUsername(username);
        String quoted = quoteIdentifier(user);
        String dropUserSql = "DROP USER " + quoted;
        String dropLoginSql = "DROP LOGIN " + quoted;
        try (Connection connection = connection(metaData)) {
            String targetCatalog;
            try {
                targetCatalog = catalog(connection);
                connection.setAutoCommit(false);
            } catch (SQLException e) {
                throw new IllegalStateException("删除 SQL Server 用户失败：初始化事务失败", e);
            }

            String step = "DROP USER";
            try {
                executeDdl(connection, dropUserSql);
                step = "USE master";
                useCatalog(connection, "master", step);
                step = "DROP LOGIN";
                executeDdl(connection, dropLoginSql);
                step = "USE " + targetCatalog;
                useCatalog(connection, targetCatalog, step);
                step = "COMMIT";
                connection.commit();
                return true;
            } catch (SQLException e) {
                rollbackQuietly(connection, e);
                throw new IllegalStateException("删除 SQL Server 用户 " + quoted + " 失败：" + step + " 失败", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("删除 SQL Server 用户失败：无法取得数据库连接", e);
        }
    }

    /**
     * 校验并规范化数据库用户名。
     *
     * @param username 用户输入的用户名
     * @return 原用户名
     * @throws IllegalArgumentException 用户名为空、超长、含非法字符或属于系统主体
     */
    static String requireUsername(String username) {
        if (username == null || username.trim().isEmpty()) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        if (username.length() > MAX_IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("用户名长度不能超过 " + MAX_IDENTIFIER_LENGTH);
        }
        if (!PRINCIPAL_PATTERN.matcher(username).matches()) {
            throw new IllegalArgumentException("非法用户名: " + username);
        }
        requireNonReserved(username, "SQL Server");
        return username;
    }

    /**
     * 校验数据库主体名。
     *
     * @param value 主体名原始值
     * @param label 主体名用途
     * @return 原主体名
     * @throws IllegalArgumentException 主体名为空、超长或含非法字符
     */
    static String requireSqlIdentifier(String value, String label) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (value.length() > MAX_IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException(label + "长度不能超过 " + MAX_IDENTIFIER_LENGTH);
        }
        if (!PRINCIPAL_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException(label + "含非法字符: " + value);
        }
        return value;
    }

    /**
     * 校验数据库主体名不命中系统主体保留名。
     *
     * @param value 主体名
     * @param label 主体名用途
     * @throws IllegalArgumentException 主体名属于系统主体
     */
    static void requireNonReserved(String value, String label) {
        if (RESERVED_USERNAMES.contains(value.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("不能使用 " + label + " 系统主体: " + value);
        }
    }

    /**
     * 校验口令，且异常消息不包含口令原文。
     *
     * @param password SQL 登录名口令
     * @return 原口令
     * @throws IllegalArgumentException 口令为空或超过 SQL Server 长度上限
     */
    static String requirePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("口令不能为空");
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("口令长度不能超过 " + MAX_PASSWORD_LENGTH);
        }
        return password;
    }

    /**
     * 为已经通过白名单校验的数据库用户或登录名添加 SQL Server 方括号。
     *
     * @param name 已校验标识符
     * @return 形如 {@code [name]} 的安全标识符
     */
    static String quoteIdentifier(String name) {
        requireNonReserved(requireSqlIdentifier(name, "SQL Server 标识符"), "SQL Server");
        return "[" + name + "]";
    }

    /**
     * 取得元数据入口对应的默认 JDBC 数据源。
     *
     * @param metaData 元数据入口
     * @return 默认 JDBC 数据源
     * @throws IllegalStateException 默认数据源未配置或不是 JDBC 数据源
     */
    static DataSource dataSource(AbstractMetaData metaData) {
        Engine engine = metaData == null ? null : metaData.getEngine();
        if (engine == null) {
            throw new IllegalStateException("SQL Server 元数据引擎未配置");
        }
        EngineDataSource<?> source = engine.getDataSource(engine.getDefaultDataSourceName());
        if (source != null && source.getSource() instanceof DataSource dataSource) {
            return dataSource;
        }
        throw new IllegalStateException("默认数据源未配置或不是 JDBC 数据源，无法执行 SQL Server 用户操作");
    }

    /**
     * 获取默认数据源的 JDBC 连接。
     *
     * @param metaData 元数据入口
     * @return JDBC 连接，调用方负责关闭
     * @throws SQLException 获取连接失败
     */
    static Connection connection(AbstractMetaData metaData) throws SQLException {
        return dataSource(metaData).getConnection();
    }

    /**
     * 读取当前连接所在数据库名。
     *
     * @param connection 当前 JDBC 连接
     * @return 当前数据库名
     * @throws SQLException 读取失败或数据库名缺失
     */
    static String catalog(Connection connection) throws SQLException {
        String catalog = connection.getCatalog();
        if (catalog == null || catalog.trim().isEmpty()) {
            throw new SQLException("无法读取 SQL Server 连接的当前数据库名");
        }
        return catalog;
    }

    /**
     * 在已打开事务的连接上切换数据库上下文。
     *
     * @param connection 当前 JDBC 连接
     * @param catalog    目标数据库名
     * @param step       失败步骤说明
     * @throws SQLException 数据库名非法或切换失败
     */
    static void useCatalog(Connection connection, String catalog, String step) throws SQLException {
        String database;
        try {
            database = requireCatalogName(catalog);
        } catch (IllegalStateException e) {
            throw new SQLException(step + " 的数据库名校验失败", e);
        }
        try (PreparedStatement statement = connection.prepareStatement("USE " + quoteCatalog(database))) {
            statement.execute();
        }
    }

    /**
     * 校验并规范化服务器内的数据库标识符。
     *
     * <p>数据库名来自连接元数据或固定的 {@code master}，先按 128 字符和保守字符集校验，
     * 再用方括号引用。方括号、单引号、分号、注释分隔符、反斜杠、控制字符与格式控制字符
     * 都被拒绝，避免日志、配置或代理层篡改连接串。</p>
     *
     * @param catalog 数据库名
     * @return 原数据库名
     * @throws IllegalStateException 数据库名非法
     */
    static String requireCatalogName(String catalog) {
        if (catalog == null || catalog.trim().isEmpty()) {
            throw new IllegalStateException("SQL Server 当前数据库名不能为空");
        }
        if (catalog.length() > MAX_IDENTIFIER_LENGTH
                || !CATALOG_PATTERN.matcher(catalog).matches()
                || containsUnsafeFormat(catalog)) {
            throw new IllegalStateException("SQL Server 当前数据库名非法: " + catalog);
        }
        return catalog;
    }

    /**
     * 检查是否含 Unicode 格式控制字符。
     *
     * <p>双引号、双向覆盖符等不可见字符会改变日志展示，也可能被某些驱动改写为分隔符；
     * 数据库名不需要这类字符，直接拒绝。</p>
     *
     * @param value 待检查文本
     * @return 含格式控制字符返回 {@code true}
     */
    private static boolean containsUnsafeFormat(String value) {
        return value.codePoints().anyMatch(codePoint -> Character.getType(codePoint) == Character.FORMAT);
    }

    /**
     * 为数据库名添加方括号。
     *
     * @param catalog 已校验数据库名
     * @return 形如 {@code [database]} 的安全标识符
     */
    static String quoteCatalog(String catalog) {
        return "[" + requireCatalogName(catalog) + "]";
    }

    /**
     * 执行无参数元数据查询。
     *
     * @param metaData 元数据入口
     * @param context  业务上下文，用于异常消息
     * @param sql      查询语句
     * @param mapper   结果行映射器
     * @param <T>      结果类型
     * @return 查询结果列表，永不为 {@code null}
     * @throws IllegalStateException 获取连接、执行查询或读取结果失败
     */
    static <T> List<T> query(AbstractMetaData metaData, String context, String sql, RowMapper<T> mapper) {
        try (Connection connection = connection(metaData);
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            List<T> rows = new ArrayList<>();
            while (resultSet.next()) {
                rows.add(mapper.map(resultSet));
            }
            return rows;
        } catch (SQLException | IllegalStateException e) {
            throw new IllegalStateException(context + "失败: " + sql, e);
        }
    }

    /**
     * 执行一条安全引用过的 T-SQL DDL。
     *
     * @param connection 当前事务连接
     * @param sql        已安全引用的 DDL
     * @throws SQLException 执行失败
     */
    private static void executeDdl(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    /**
     * 通过 {@code sp_executesql} 创建 SQL 登录名。
     *
     * <p>用户名与口令都是外层 {@link PreparedStatement} 参数。内部 T-SQL 用
     * {@code QUOTENAME(@name, '[')} 引用标识符、{@code QUOTENAME(@password, '''')}
     * 生成带单引号并已转义口令字面量，再交给 {@code CREATE LOGIN}。这样既满足 T-SQL
     * 要求最终 DDL 中为字面量，又不在 Java 源码中拼接口令。</p>
     *
     * @param connection 当前事务连接
     * @param username   已校验用户名
     * @param password   已校验口令
     * @throws SQLException 执行失败
     */
    static void createLogin(Connection connection, String username, String password) throws SQLException {
        executeLoginDdl(connection, "CREATE LOGIN ", username, password,
                "创建 SQL 登录名");
    }

    /**
     * 通过 {@code sp_executesql} 修改 SQL 登录名口令。
     *
     * <p>数据库用户自身没有口令，修改目标是服务器登录名。外层 JDBC 参数承载登录名和新口令，
     * T-SQL 内部使用 {@code QUOTENAME} 生成最终 {@code ALTER LOGIN} 所需的字面量。</p>
     *
     * @param connection 当前事务连接
     * @param username   已校验登录名
     * @param password   已校验新口令
     * @throws SQLException 执行失败
     */
    static void alterLoginPassword(Connection connection, String username, String password) throws SQLException {
        executeLoginDdl(connection, "ALTER LOGIN ", username, password,
                "修改 SQL 登录名口令");
    }

    /**
     * 执行登录名口令相关 DDL 的公共外层语句。
     *
     * <p>外层 {@link PreparedStatement} 只有两个参数：用户名和口令。存储过程显式写成
     * {@code master.sys.sp_executesql}，避免当前数据库上下文或同名对象影响分发；内部 SQL 的
     * 参数声明固定为 {@code sysname} 与 {@code nvarchar(128)}，不插入任何调用方可控的 SQL 片段。</p>
     *
     * @param connection    当前事务连接
     * @param commandPrefix T-SQL 命令前缀
     * @param username      已校验登录名
     * @param password      已校验口令
     * @param label         业务上下文
     * @throws SQLException 执行失败
     */
    private static void executeLoginDdl(Connection connection, String commandPrefix, String username,
                                        String password, String label) throws SQLException {
        // 关键：把整段 T-SQL 作为 @stmt 的**参数**传给 sp_executesql，而不是在外层拼 N'...'。
        // 外层拼字符串要处理「T-SQL 转义 × SQL 字符串转义」两层引号，极易出错（实测报
        // Incorrect syntax near '+' / Unclosed quotation mark）。作为参数传只有一层。
        String statementText = "DECLARE @s nvarchar(max) = N'" + commandPrefix.replace("'", "''")
                + "' + QUOTENAME(@name, N'[') + N' WITH PASSWORD = '"
                + " + QUOTENAME(@password, N'''''') + N';'; EXEC(@s);";
        String sql = "EXEC master.sys.sp_executesql @stmt = ?, "
                + "@params = N'@name sysname, @password nvarchar(128)', @name = ?, @password = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, statementText);
            statement.setString(2, requireSqlIdentifier(username, label + " 的登录名"));
            statement.setString(3, requirePassword(password));
            statement.execute();
        }
    }

    /**
     * 判断查询异常是否由服务器主体目录不可见引起。
     *
     * <p>SQL Server 的目录视图通常按权限过滤行；只有服务器主体目录明确不可访问时，
     * 才应退化为不读取登录名状态的查询。权限错误码 {@code 229}（EXECUTE 被拒绝）、
     * {@code 300}（VIEW SERVER STATE 被拒绝）以及 ANSI SQLState {@code 42501}
     * 都只触发本次列表降级，创建、修改、删除仍会把真实权限错误原样抛出。</p>
     *
     * <p>错误码 {@code 4060}（无法打开登录所请求的数据库）与 {@code 18456}
     * （登录失败）属于连接级故障，不能降级为“没有用户”，必须让调用方看到连接错误。</p>
     *
     * @param error 查询异常
     * @return 原因链中存在服务器目录权限错误时返回 {@code true}
     */
    private static boolean isPermissionDenied(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                int code = sqlException.getErrorCode();
                String state = sqlException.getSQLState();
                if (code == 4060 || code == 18456) {
                    return false;
                }
                if (code == 229 || code == 300 || "42501".equals(state)) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 回滚事务，并把回滚失败作为原始异常的抑制异常保留。
     *
     * @param connection 当前连接
     * @param original   触发回滚的原始异常
     */
    private static void rollbackQuietly(Connection connection, SQLException original) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            original.addSuppressed(rollbackError);
        }
    }

    /**
     * JDBC 结果行映射器。
     *
     * @param <T> 目标类型
     */
    @FunctionalInterface
    interface RowMapper<T> {

        /**
         * 把结果集当前行转换成目标对象。
         *
         * @param resultSet 已定位到当前行的结果集
         * @return 映射结果
         * @throws SQLException 读取列失败
         */
        T map(ResultSet resultSet) throws SQLException;
    }

    /**
     * 创建 SQL 登录名与数据库用户的两步构建器。
     *
     * <p>这两步位于同一连接、同一显式事务中；任一步失败都会回滚。</p>
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class CreateStep implements UserCreateBuilder {

        /**
         * 元数据入口。
         */
        private final AbstractMetaData metaData;

        /**
         * 待创建的用户名，同时也是登录名。
         */
        private final String username;

        /**
         * 待设置的 SQL 登录名口令。
         */
        private String password;

        /**
         * 构造创建步骤。
         *
         * @param metaData 元数据入口
         * @param username 已校验用户名
         */
        private CreateStep(AbstractMetaData metaData, String username) {
            this.metaData = metaData;
            this.username = username;
        }

        /**
         * 设置 SQL 登录名的口令。
         *
         * @param password 明文口令
         * @return 当前构建器
         * @throws IllegalArgumentException 口令为空或超长
         */
        @Override
        public UserCreateBuilder withPassword(String password) {
            this.password = requirePassword(password);
            return this;
        }

        /**
         * SQL Server 用户不绑定来源主机，此参数被明确忽略。
         *
         * @param host 来源主机
         * @return 当前构建器
         */
        @Override
        public UserCreateBuilder withHost(String host) {
            return this;
        }

        /**
         * 在同一连接和事务中创建登录名及数据库用户。
         *
         * @return 两步均成功时返回 {@code true}
         * @throws IllegalStateException 未设置口令、连接失败、任一步失败或提交失败
         */
        @Override
        public boolean execute() {
            if (password == null) {
                throw new IllegalStateException("创建 SQL Server 用户必须设置登录名口令");
            }
            String quoted = quoteIdentifier(username);
            String userSql = "CREATE USER " + quoted + " FOR LOGIN " + quoted;

            try (Connection connection = connection(metaData)) {
                String targetCatalog;
                try {
                    targetCatalog = catalog(connection);
                    connection.setAutoCommit(false);
                } catch (SQLException e) {
                    throw new IllegalStateException(
                            "创建 SQL Server 用户 " + quoted + " 失败：初始化事务失败", e);
                }

                String step = "USE master";
                try {
                    useCatalog(connection, "master", step);
                    step = "CREATE LOGIN";
                    createLogin(connection, username, password);
                    step = "USE " + targetCatalog;
                    useCatalog(connection, targetCatalog, step);
                    step = "CREATE USER";
                    executeDdl(connection, userSql);
                    step = "COMMIT";
                    connection.commit();
                    return true;
                } catch (SQLException e) {
                    rollbackQuietly(connection, e);
                    throw new IllegalStateException(
                            "创建 SQL Server 用户 " + quoted + " 失败：" + step + " 失败", e);
                }
            } catch (SQLException e) {
                throw new IllegalStateException(
                        "创建 SQL Server 用户 " + quoted + " 失败：无法取得数据库连接", e);
            }
        }
    }

    /**
     * 修改 SQL 登录名口令的构建器。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class AlterStep implements UserAlterBuilder {

        /**
         * 元数据入口。
         */
        private final AbstractMetaData metaData;

        /**
         * 与数据库用户同名的登录名。
         */
        private final String username;

        /**
         * 新口令；{@code null} 表示没有设置变更。
         */
        private String password;

        /**
         * 构造修改步骤。
         *
         * @param metaData 元数据入口
         * @param username 已校验用户名
         */
        private AlterStep(AbstractMetaData metaData, String username) {
            this.metaData = metaData;
            this.username = username;
        }

        /**
         * 设置登录名的新口令。
         *
         * @param password 新明文口令
         * @return 当前构建器
         * @throws IllegalArgumentException 口令为空或超长
         */
        @Override
        public UserAlterBuilder withPassword(String password) {
            this.password = requirePassword(password);
            return this;
        }

        /**
         * SQL Server 用户不绑定来源主机，此参数被明确忽略。
         *
         * @param host 来源主机
         * @return 当前构建器
         */
        @Override
        public UserAlterBuilder withHost(String host) {
            return this;
        }

        /**
         * 执行登录名口令修改；没有设置口令时不假装成功。
         *
         * @return 实际执行了 {@code ALTER LOGIN} 时返回 {@code true}，无变更时返回 {@code false}
         * @throws IllegalStateException 获取连接或执行 {@code ALTER LOGIN} 失败
         */
        @Override
        public boolean execute() {
            if (password == null) {
                return false;
            }
            String quoted = quoteIdentifier(username);
            try (Connection connection = connection(metaData)) {
                alterLoginPassword(connection, username, password);
                return true;
            } catch (SQLException e) {
                throw new IllegalStateException(
                        "修改 SQL Server 登录名 " + quoted + " 的口令失败：ALTER LOGIN 失败", e);
            }
        }
    }
}
