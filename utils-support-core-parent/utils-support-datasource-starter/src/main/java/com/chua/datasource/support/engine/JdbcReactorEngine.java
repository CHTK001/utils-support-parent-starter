package com.chua.datasource.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.database.JdbcUtils;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaQueryWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaUpdateWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaDeleteWrapper;
import com.chua.common.support.network.net.NetAddress;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datasource.support.wrapper.ReactorLambdaDeleteWrapper;
import com.chua.datasource.support.wrapper.ReactorLambdaQueryWrapper;
import com.chua.datasource.support.wrapper.ReactorLambdaUpdateWrapper;
import io.r2dbc.spi.*;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static io.r2dbc.spi.ConnectionFactoryOptions.*;
import java.sql.SQLFeatureNotSupportedException;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * JDBC 统一响应式引擎，根据数据源数量和类型自动选择执行路径。
 *
 * <p><b>单数据源模式：</b>直接通过 R2DBC 连接工厂执行，真正非阻塞。</p>
 * <pre>{@code
 * ReactorEngine engine = ReactorEngine.create("jdbc");
 * engine.addDataSource("mysql", "jdbc:mysql://localhost:3306/mydb", "root", "password");
 * // 直接 R2DBC 执行
 * }</pre>
 *
 * <p><b>多数据源模式：</b>自动路由到 {@link DataSourceConversion} SPI（如 Calcite 联邦查询）。</p>
 * <pre>{@code
 * ReactorEngine engine = ReactorEngine.create("jdbc");
 * engine.addDataSource("ds1", "jdbc:mysql://host1:3306/db1", "root", "pwd1");
 * engine.addDataSource("ds2", "jdbc:postgresql://host2:5432/db2", "user", "pwd2");
 * // 自动使用 Calcite 联邦查询
 * }</pre>
 *
 * <p>支持的数据库类型（根据 JDBC URL 自动识别并创建对应 R2DBC 连接工厂）：</p>
 * <ul>
 *   <li>MySQL — {@code jdbc:mysql://...}</li>
 *   <li>PostgreSQL — {@code jdbc:postgresql://...}</li>
 *   <li>MariaDB — {@code jdbc:mariadb://...}</li>
 *   <li>H2 — {@code jdbc:h2:...}</li>
 *   <li>SQL Server — {@code jdbc:sqlserver://...}</li>
 *   <li>Oracle — {@code jdbc:oracle:...}</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.43
 */
@Spi("jdbc")
public class JdbcReactorEngine implements ReactorEngine {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(JdbcReactorEngine.class);

    /**
     * 同步委托引擎（伪响应式模式使用，可空）
    */
    protected final Engine delegate;

    /**
     * 默认构造器，纯 R2DBC / 联邦模式使用。
     */
    public JdbcReactorEngine() {
        this(null);
    }

    /**
     * 伪响应式模式构造器，内部持有同步 {@link Engine}。
     *
     * @param delegate 同步委托引擎
     */
    protected JdbcReactorEngine(Engine delegate) {
        this.delegate = delegate;
    }

    /**
     * 默认数据源名称
    */
    private String defaultDataSourceName;

    /**
     * 数据源名称 → R2DBC 连接工厂（单数据源模式使用）
    */
    private final Map<String, ConnectionFactory> r2dbcFactories = new ConcurrentHashMap<>();

    /**
     * 数据源名称 → JDBC DataSource（多数据源模式使用）
    */
    private final Map<String, DataSource> jdbcDataSources = new ConcurrentHashMap<>();

    /**
     * 数据源名称 → 方言
    */
    private final Map<String, Dialect> dialects = new ConcurrentHashMap<>();

    /**
     * 统一的联邦数据源（多数据源模式）
    */
    private DataSource unifiedDataSource;

    /**
     * 添加 JDBC 数据源。根据数据源数量自动切换执行模式。
     *
     * @param name      数据源名称
     * @param jdbcUrl   JDBC URL（如 jdbc:mysql://localhost:3306/mydb）
     * @param username  用户名
     * @param password  密码
     * @return this
     */
    public JdbcReactorEngine addDataSource(String name, String jdbcUrl, String username, String password) {
        if (jdbcUrl == null) {
            throw new IllegalArgumentException("JDBC URL cannot be null");
        }

        // 检测是否为 R2DBC URL
        if (jdbcUrl.startsWith("r2dbc:")) {
            r2dbcFactories.put(name, buildConnectionFactory(jdbcUrl, username, password));
        } else {
            // JDBC URL → R2DBC URL 转换；无对应 r2dbc 驱动（如 sqlite）时
            // 静默降级为纯 JDBC 路径，由 query() 按 jdbcDataSources 兜底
            String r2dbcUrl = convertJdbcToR2dbc(jdbcUrl);
            try {
                r2dbcFactories.put(name, buildConnectionFactory(r2dbcUrl, username, password));
            } catch (Exception e) {
                log.debug("数据源 {} 无 r2dbc 驱动（{}），降级为纯 JDBC 路径: {}",
                        name, e.getMessage(), jdbcUrl);
            }
            jdbcDataSources.put(name, createJdbcDataSource(jdbcUrl, username, password));
        }

        Dialect dialect = detectDialect(jdbcUrl);
        if (dialect != null) {
            dialects.put(name, dialect);
        }

        if (defaultDataSourceName == null) {
            defaultDataSourceName = name;
        }

        // 多数据源时重建联邦
        if (r2dbcFactories.size() > 1 || jdbcDataSources.size() > 1) {
            buildUnifiedDataSource();
        }

        return this;
    }

    /**
     * 注册 JDBC 数据源到响应式路径（伪响应式模式，boundedElastic 上执行）。
     *
     * @param name     数据源名称
     * @param jdbcUrl  JDBC URL（如 jdbc:mysql://localhost:3306/mydb）
     * @param username 用户名
     * @param password 密码
     */
    protected void registerJdbcDataSource(String name, String jdbcUrl, String username, String password) {
        addDataSource(name, jdbcUrl, username, password);
    }

    /**
     * 添加 R2DBC 数据源（直接传入 R2DBC URL）。
     *
     * @param name     数据源名称
     * @param r2dbcUrl R2DBC URL（如 r2dbc:h2:mem://testdb）
     * @return this
     */
    public JdbcReactorEngine addDataSource(String name, String r2dbcUrl) {
        // 兼容传入 JDBC URL 的情况，自动转换为 R2DBC URL
        String url = r2dbcUrl;
        if (url != null && !url.startsWith("r2dbc:")) {
            url = convertJdbcToR2dbc(url);
        }
        r2dbcFactories.put(name, buildConnectionFactory(url, null, null));
        Dialect dialect = detectR2dbcDialect(url);
        if (dialect != null) {
            dialects.put(name, dialect);
        } else {
            log.warn("未识别的 r2dbc URL（{}），方言未注册，分页与方言相关功能将不可用", url);
        }
        if (defaultDataSourceName == null) {
            defaultDataSourceName = name;
        }
        if (r2dbcFactories.size() > 1) {
            buildUnifiedDataSource();
        }
        return this;
    }

    /**
     * 添加 R2DBC 连接工厂。
     *
     * @param name     数据源名称
     * @param factory  R2DBC 连接工厂
     * @param dialect  方言
     * @return this
     */
    public JdbcReactorEngine addDataSource(String name, ConnectionFactory factory, Dialect dialect) {
        if (factory == null) {
            throw new IllegalArgumentException("ConnectionFactory 不能为空: " + name);
        }
        r2dbcFactories.put(name, factory);
        if (dialect != null) {
            dialects.put(name, dialect);
        }
        if (defaultDataSourceName == null) {
            defaultDataSourceName = name;
        }
        if (r2dbcFactories.size() > 1) {
            buildUnifiedDataSource();
        }
        return this;
    }

    /**
     * 构建统一数据源（多数据源联邦）。
     */
    private void buildUnifiedDataSource() {
        if (jdbcDataSources.isEmpty()) {
            // 只有 R2DBC 工厂，无法直接联邦，退回单数据源模式
            return;
        }
        List<DataSource> sources = Wraps.list(jdbcDataSources.values());
        DataSourceConversion conversion = ServiceProvider.of(DataSourceConversion.class).getDefault();
        if (conversion == null) {
            throw new IllegalStateException(
                    "多数据源联邦查询需要 DataSourceConversion SPI 实现（如 calcite 模块），当前 classpath 未找到；请只保留单数据源或引入实现");
        }
        unifiedDataSource = conversion.convert(sources, new DataSourceEnvironment("jdbc-reactor", null, null, null));
    }

    /**
    /**
     * 构建 R2DBC ConnectionFactory，正确处理用户名密码。
     * @param password 设置认证密码
     * @param url 字符串
     * @param username 设置用户名
     * @return 返回值
    */
    private static ConnectionFactory buildConnectionFactory(String url, String username, String password) {
        ConnectionFactoryOptions parsed = ConnectionFactoryOptions.parse(url);
        ConnectionFactoryOptions.Builder builder = ConnectionFactoryOptions.builder();

        // 复制所有已解析的选项
        Object val;
        if ((val = parsed.getValue(DRIVER)) != null) {
            builder.option(DRIVER, (String) val);
        }
        if ((val = parsed.getValue(HOST)) != null) {
            builder.option(HOST, (String) val);
        }
        if ((val = parsed.getValue(PORT)) != null) {
            builder.option(PORT, (Integer) val);
        }
        if ((val = parsed.getValue(DATABASE)) != null) {
            builder.option(DATABASE, (String) val);
        }
        if ((val = parsed.getValue(PROTOCOL)) != null) {
            builder.option(PROTOCOL, (String) val);
        }
        if ((val = parsed.getValue(SSL)) != null) {
            // URL 上的 ?ssl=true 会被解析成字符串而非布尔值，直接强转会抛
            // ClassCastException，使「带 ssl 参数的数据源」整体注册失败；此处按布尔语义收敛
            builder.option(SSL, val instanceof Boolean b
                    ? b : Boolean.parseBoolean(String.valueOf(val).trim()));
        }

        // 特殊处理：H2 mem/file 模式，URL 解析会把 database 当成 host
        // 例如 r2dbc:h2:mem://testdb → host=testdb, database=null
        // 需要修正为 database=testdb, host=null
        String driver = (String) parsed.getValue(DRIVER);
        String protocol = (String) parsed.getValue(PROTOCOL);
        if ("h2".equals(driver) && ("mem".equals(protocol) || "file".equals(protocol))) {
            String host = (String) parsed.getValue(HOST);
            String db = (String) parsed.getValue(DATABASE);
            if (host != null && db == null) {
                // 这是 H2 mem/file 模式，host 实际是 database 名
                builder.option(DATABASE, host);
                // 不设置 HOST（移除默认的 null 值）
            }
        }

        if (StringUtils.isNotEmpty(username)) {
            builder.option(USER, username);
        }
        if (StringUtils.isNotEmpty(password)) {
            builder.option(PASSWORD, password);
        }
        return ConnectionFactories.get(builder.build());
    }

    /**
     * 将 JDBC URL 转换为 R2DBC URL。 <ul> <li>jdbc:h2:mem:testdb → r2dbc:h2:mem://testdb</li> <li>jdbc:h2:file:./testdb → r2dbc:h2:file:///./testdb</li> <li>jdbc:mysql://host:3306/db → r2dbc:mysql://host:3306/db</li> </ul>
     * @param jdbcUrl 字符串
     * @return 返回值
    */
    private static String convertJdbcToR2dbc(String jdbcUrl) {
        if (jdbcUrl == null) {
            throw new IllegalArgumentException("JDBC URL cannot be null");
        }
        String r2dbcUrl = jdbcUrl.replaceFirst("^jdbc:", "r2dbc:");
        // H2 内存/文件模式: jdbc:h2:mem:testdb → r2dbc:h2:mem://testdb
        int h2Idx = r2dbcUrl.indexOf("r2dbc:h2:");
        if (h2Idx >= 0) {
            String suffix = r2dbcUrl.substring(h2Idx + "r2dbc:h2:".length());
            int colonIdx = suffix.indexOf(':');
            if (colonIdx >= 0) {
                String protocol = suffix.substring(0, colonIdx); // "mem" or "file"
                String database = suffix.substring(colonIdx + 1);
                return "r2dbc:h2:" + protocol + "://" + database;
            }
        }
        return r2dbcUrl;
    }

    /**
     * 根据 JDBC URL 检测方言，经 Dialect SPI（META-INF/extensions）解析。
     * @param jdbcUrl 字符串
     * @return 返回值
    */
    private Dialect detectDialect(String jdbcUrl) {
        return resolveDialectByScheme(jdbcUrl, "jdbc:");
    }

    /**
     * 根据 R2DBC URL 检测方言，经 Dialect SPI（META-INF/extensions）解析。
     * @param r2dbcUrl 字符串
     * @return 返回值
    */
    private Dialect detectR2dbcDialect(String r2dbcUrl) {
        return resolveDialectByScheme(r2dbcUrl, "r2dbc:");
    }

    /**
     * 从 URL 提取 scheme 段并走 SPI 查方言；未命中返回 null。
     *
     * @param url    JDBC 或 R2DBC URL
     * @param prefix 期望的 URL 前缀（jdbc: 或 r2dbc:）
     * @return 方言实例，未识别时 null
     */
    private Dialect resolveDialectByScheme(String url, String prefix) {
        String scheme = extractScheme(url, prefix);
        if (scheme == null) {
            return null;
        }
        if ("mssql".equals(scheme)) {
            scheme = "sqlserver";
        }
        Dialect dialect = Dialect.getExtension(scheme);
        if (dialect == null) {
            log.warn("Dialect SPI 未登记协议 '{}'，该数据源无方言（分页/方言相关能力不可用）", scheme);
        }
        return dialect;
    }

    /**
     * 截取 URL 前缀后的驱动名（到下一个分隔符为止）。
     *
     * @param url    待解析 URL
     * @param prefix 协议前缀
     * @return 驱动名，不匹配前缀或为空时 null
     */
    private static String extractScheme(String url, String prefix) {
        if (url == null) {
            return null;
        }
        String lower = url.toLowerCase();
        if (!lower.startsWith(prefix)) {
            return null;
        }
        String rest = url.substring(prefix.length());
        int cut = rest.length();
        for (char sep : new char[]{':', '/', ';', '?'}) {
            int idx = rest.indexOf(sep);
            if (idx >= 0 && idx < cut) {
                cut = idx;
            }
        }
        String scheme = rest.substring(0, cut).trim();
        return scheme.isEmpty() ? null : scheme;
    }

    /**
     * 创建 JDBC DataSource（用于多数据源联邦）。
     * @param jdbcUrl 字符串
     * @param password 设置认证密码
     * @param username 设置用户名
     * @return 返回值
    */
    private static DataSource createJdbcDataSource(String jdbcUrl, String username, String password) {
        // 使用 DriverManager 创建简单 DataSource
        final String finalUrl = jdbcUrl;
        final String finalUser = username;
        final String finalPass = password;
        return new DataSource() {
            @Override
            public java.sql.Connection getConnection() throws java.sql.SQLException {
                if (StringUtils.isNotEmpty(finalUser)) {
                    java.util.Properties props = new java.util.Properties();
                    props.put("user", finalUser);
                    if (finalPass != null) {
                        props.put("password", finalPass);
                    }
                    return JdbcUtils.getConnection(finalUrl, props);
                }
                return JdbcUtils.getConnection(finalUrl);
            }
            @Override
            public java.sql.Connection getConnection(String username, String password) throws java.sql.SQLException {
                return getConnection();
            }
            @Override
            public <T> T unwrap(Class<T> iface) throws java.sql.SQLException { return null; }
            @Override
            public boolean isWrapperFor(Class<?> iface) throws java.sql.SQLException { return false; }
            @Override
            public java.io.PrintWriter getLogWriter() throws java.sql.SQLException { return null; }
            @Override
            public void setLogWriter(java.io.PrintWriter out) throws java.sql.SQLException {}
            @Override
            public void setLoginTimeout(int seconds) throws java.sql.SQLException {}
            @Override
            public int getLoginTimeout() throws java.sql.SQLException { return 0; }
            @Override
            public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException { return null; }
        };
    }

    /**
     * 获取默认数据源名称。
     * @return 返回值
    */
    public String getDefaultDataSourceName() {
        return defaultDataSourceName;
    }

    /**
     * 获取指定数据源的 R2DBC 连接工厂。
     * @param name 字符串
     * @return 返回值
    */
    public ConnectionFactory getR2dbcFactory(String name) {
        return r2dbcFactories.get(name);
    }

    /**
     * 获取指定数据源的方言。
     * @param name 字符串
     * @return 返回值
    */
    public Dialect getDialect(String name) {
        return dialects.get(name);
    }

    /**
     * 是否多数据源模式。
     * @return 返回值
    */
    public boolean isMultiDataSource() {
        return r2dbcFactories.size() > 1 || jdbcDataSources.size() > 1;
    }

    /**
     * 获取指定数据源的同步 SQL 执行器。
     *
     * <p>按「R2DBC 工厂优先、JDBC 兜底」的顺序选择，与 {@link #query(String, Object...)} 的路径判定
     * 保持一致。早期 Lambda 包装器只查 R2DBC 工厂，导致 sqlite 这类没有 r2dbc 驱动的数据源
     * 一旦走 Lambda 查询就抛「连接工厂未配置」——尽管 {@link #execute(String, Object...)}
     * 早已能通过 JDBC 兜底正常工作。</p>
     *
     * @param name 数据源名称，null 表示默认数据源
     * @return SQL 执行器，数据源不存在时返回 null
     */
    public SqlExecutor getExecutor(String name) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return new JdbcSqlExecutorWrapper(unifiedDataSource, dialects.get(defaultDataSourceName));
        }
        String target = name != null ? name : defaultDataSourceName;
        if (target == null) {
            return null;
        }
        ConnectionFactory factory = r2dbcFactories.get(target);
        if (factory != null) {
            return new R2dbcSqlExecutorWrapper(factory, dialects.get(target));
        }
        DataSource jdbc = jdbcDataSources.get(target);
        if (jdbc != null) {
            return new JdbcSqlExecutorWrapper(jdbc, dialects.get(target));
        }
        return null;
    }

    /**
     * 获取默认数据源的同步 SQL 执行器。
     *
     * @return SQL 执行器，未配置数据源时返回 null
     */
    public SqlExecutor getExecutor() {
        return getExecutor(defaultDataSourceName);
    }

    // ==================== ReactorEngine 接口实现 ====================

    @Override
    public <T> ReactorLambdaQueryWrapper<T> query(Class<T> entityClass) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            // 多数据源模式：通过统一 DataSource 执行
            return new ReactorLambdaQueryWrapper<>(new UnifiedEngineAdapter(unifiedDataSource), entityClass);
        }
        // 单数据源模式：通过 R2DBC 执行
        return new ReactorLambdaQueryWrapper<>(new R2dbcEngineAdapter(), entityClass);
    }

    @Override
    public <T> ReactorLambdaUpdateWrapper<T> update(Class<T> entityClass) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return new ReactorLambdaUpdateWrapper<>(new UnifiedEngineAdapter(unifiedDataSource), entityClass);
        }
        return new ReactorLambdaUpdateWrapper<>(new R2dbcEngineAdapter(), entityClass);
    }

    @Override
    public <T> ReactorLambdaDeleteWrapper<T> delete(Class<T> entityClass) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return new ReactorLambdaDeleteWrapper<>(new UnifiedEngineAdapter(unifiedDataSource), entityClass);
        }
        return new ReactorLambdaDeleteWrapper<>(new R2dbcEngineAdapter(), entityClass);
    }

    @Override
    public Flux<Map<String, Object>> query(String sql, Object... params) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return queryViaJdbc(unifiedDataSource, sql, params);
        }
        if (defaultDataSourceName == null) {
            return Flux.error(new IllegalStateException("未配置数据源，无法执行查询"));
        }
        if (!r2dbcFactories.containsKey(defaultDataSourceName)
                && jdbcDataSources.containsKey(defaultDataSourceName)) {
            return queryViaJdbc(jdbcDataSources.get(defaultDataSourceName), sql, params);
        }
        return queryViaR2dbc(defaultDataSourceName, sql, params);
    }

    @Override
    public <T> Flux<T> query(String sql, Class<T> rowType, Object... params) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return queryTypedViaJdbc(unifiedDataSource, sql, rowType, params);
        }
        if (defaultDataSourceName == null) {
            return Flux.error(new IllegalStateException("未配置数据源，无法执行查询"));
        }
        if (!r2dbcFactories.containsKey(defaultDataSourceName)
                && jdbcDataSources.containsKey(defaultDataSourceName)) {
            return queryTypedViaJdbc(jdbcDataSources.get(defaultDataSourceName), sql, rowType, params);
        }
        return queryTypedViaR2dbc(defaultDataSourceName, sql, rowType, params);
    }

    @Override
    public Mono<Integer> execute(String sql, Object... params) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return executeViaJdbc(unifiedDataSource, sql, params);
        }
        if (defaultDataSourceName == null) {
            return Mono.error(new IllegalStateException("未配置数据源，无法执行语句"));
        }
        if (!r2dbcFactories.containsKey(defaultDataSourceName)
                && jdbcDataSources.containsKey(defaultDataSourceName)) {
            return executeViaJdbc(jdbcDataSources.get(defaultDataSourceName), sql, params);
        }
        return executeViaR2dbc(defaultDataSourceName, sql, params);
    }

    @Override
    public Flux<Integer> batch(String sql, List<Object[]> batchParams) {
        if (isMultiDataSource() && unifiedDataSource != null) {
            return batchViaJdbc(unifiedDataSource, sql, batchParams);
        }
        if (defaultDataSourceName == null) {
            throw new IllegalStateException("未配置数据源，无法执行批次");
        }
        if (!r2dbcFactories.containsKey(defaultDataSourceName)
                && jdbcDataSources.containsKey(defaultDataSourceName)) {
            return batchViaJdbc(jdbcDataSources.get(defaultDataSourceName), sql, batchParams);
        }
        return batchViaR2dbc(defaultDataSourceName, sql, batchParams);
    }

    // ==================== R2DBC 执行路径（单数据源） ====================

    /**
     * query Via R2dbc
     * @param name 字符串
     * @param params 参数
     * @param sql 字符串
     * @return 返回值
    */
    private Flux<Map<String, Object>> queryViaR2dbc(String name, String sql, Object... params) {
        ConnectionFactory factory = r2dbcFactories.get(name);
        if (factory == null) {
            throw new IllegalStateException("数据源 '" + name + "' 未配置");
        }
        return Flux.usingWhen(
                Mono.from(factory.create()),
                conn -> Flux.from(executeStatement(conn, sql, params))
                        .flatMap(result -> Flux.from(result.map(this::toMap))),
                conn -> Mono.from(conn.close()));
    }

    private <T> Flux<T> queryTypedViaR2dbc(String name, String sql, Class<T> rowType, Object... params) {
        ConnectionFactory factory = r2dbcFactories.get(name);
        if (factory == null) {
            throw new IllegalStateException("数据源 '" + name + "' 未配置");
        }
        return Flux.usingWhen(
                Mono.from(factory.create()),
                conn -> Flux.from(executeStatement(conn, sql, params))
                        .flatMap(result -> Flux.from(result.map((row, meta) -> toObject(row, rowType)))),
                conn -> Mono.from(conn.close()));
    }

    /**
     * execute Via R2dbc
     * @param name 字符串
     * @param params 参数
     * @param sql 字符串
     * @return 返回值
    */
    private Mono<Integer> executeViaR2dbc(String name, String sql, Object... params) {
        ConnectionFactory factory = r2dbcFactories.get(name);
        if (factory == null) {
            throw new IllegalStateException("数据源 '" + name + "' 未配置");
        }
        // MySQL 驱动（asyncer r2dbc-mysql 1.4.2）的 getRowsUpdated() 内部使用 MonoReduce
        // 对 Integer emission 做 Long 聚合时产生 ClassCastException，这是驱动层 bug。
        // 通过 onErrorResume 降级到同步 JDBC 执行，保证生产可用性。
        return Mono.usingWhen(
                Mono.from(factory.create()),
                conn -> Flux.from(executeStatement(conn, sql, params))
                        .flatMap(result -> safeGetRowsUpdated(result))
                        .collectList()
                        .map(list -> list.stream().mapToLong(Long::longValue).sum()),
                conn -> Mono.from(conn.close()))
                .map(l -> l.intValue())
                .defaultIfEmpty(0);
    }

    /**
     * 安全获取 rowsUpdated：H2 多语句批量执行时非 DML Result 会抛出异常，MySQL 驱动的 getRowsUpdated() 内部 MonoReduce 对 Integer/Long 不兼容（驱动层 bug）。 该 bug 发生在语句已执行成功之后（服务端已生效），因此按结果级恢复为"已执行、行数未知"， 绝不重放语句（重放会造成双写）。
     * @param result 参数
     * @return 返回值
    */
    private Flux<Long> safeGetRowsUpdated(io.r2dbc.spi.Result result) {
        try {
            return Flux.from(result.getRowsUpdated())
                    .map(v -> v instanceof Number n ? n.longValue() : 0L)
                    .onErrorResume(ClassCastException.class, e -> {
                        log.warn("r2dbc 驱动 getRowsUpdated 类型解析失败（语句已执行，按 1 行计）: {}", e.getMessage(), e);
                        return Flux.just(1L);
                    });
        } catch (Exception e) {
            log.warn("getRowsUpdated 装配失败，该结果按 0 行计: {}", e.getMessage(), e);
            return Flux.empty();
        }
    }

    /**
     * batch Via R2dbc
     * @param batchParams 参数
     * @param name 字符串
     * @param sql 字符串
     * @return 返回值
    */
    /**
     * 按批次逐条执行并逐批发出影响行数。
     *
     * <p>接口约定是「每批操作影响的行数」（对应 {@link SqlExecutor#batch} 的 {@code int[]}），
     * 因此这里必须每个批次发出一个元素。早期实现把各批行数 {@code sum} 成单个值再发出，
     * 调用方拿到的是「一个总数」而不是「逐批行数」，与 JDBC 路径的行为不一致。</p>
     *
     * @param name        数据源名称
     * @param sql         SQL 模板
     * @param batchParams 批量参数列表
     * @return 每批影响行数的 Flux
     */
    private Flux<Integer> batchViaR2dbc(String name, String sql, List<Object[]> batchParams) {
        ConnectionFactory factory = r2dbcFactories.get(name);
        if (factory == null) {
            throw new IllegalStateException("数据源 '" + name + "' 未配置");
        }
        if (CollectionUtils.isEmpty(batchParams)) {
            return Flux.empty();
        }
        return Flux.usingWhen(
                Mono.from(factory.create()),
                conn -> Flux.fromIterable(batchParams)
                        .concatMap(paramArray -> {
                            Statement stmt = conn.createStatement(sql);
                            bindParams(stmt, paramArray);
                            return Flux.from(stmt.execute())
                                    .flatMap(JdbcReactorEngine.this::safeGetRowsUpdated)
                                    .reduce(0L, Long::sum)
                                    .map(Long::intValue)
                                    .flux();
                        }),
                conn -> Mono.from(conn.close()));
    }

    // ==================== JDBC 执行路径（多数据源联邦） ====================

    /**
     * query Via Jdbc
     * @param ds 数据源
     * @param params 参数
     * @param sql 字符串
     * @return 返回值
    */
    private Flux<Map<String, Object>> queryViaJdbc(DataSource ds, String sql, Object... params) {
        return Mono.fromCallable(() -> {
            List<Map<String, Object>> result = Wraps.list();
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    java.sql.ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    while (rs.next()) {
                        Map<String, Object> row = Wraps.linkedMap();
                        for (int i = 1; i <= colCount; i++) {
                            row.put(meta.getColumnLabel(i), rs.getObject(i));
                        }
                        result.add(row);
                    }
                }
            }
            return result;
        }).flatMapMany(Flux::fromIterable);
    }

    private <T> Flux<T> queryTypedViaJdbc(DataSource ds, String sql, Class<T> rowType, Object... params) {
        return Mono.fromCallable(() -> {
            List<T> result = Wraps.list();
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    java.sql.ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    while (rs.next()) {
                        T instance = newRowInstance(rowType);
                        for (int i = 1; i <= colCount; i++) {
                            String label = meta.getColumnLabel(i);
                            Object value = rs.getObject(i);
                            if (value != null) {
                                putValue(instance, label, value);
                            }
                        }
                        result.add(instance);
                    }
                }
            }
            return result;
        }).flatMapMany(Flux::fromIterable);
    }

    /**
     * execute Via Jdbc
     * @param ds 数据源
     * @param params 参数
     * @param sql 字符串
     * @return 返回值
    */
    private Mono<Integer> executeViaJdbc(DataSource ds, String sql, Object... params) {
        return Mono.fromCallable(() -> {
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                return ps.executeUpdate();
            }
        });
    }

    /**
     * batch Via Jdbc
     * @param batchParams 参数
     * @param ds 数据源
     * @param sql 字符串
     * @return 返回值
    */
    private Flux<Integer> batchViaJdbc(DataSource ds, String sql, List<Object[]> batchParams) {
        if (CollectionUtils.isEmpty(batchParams)) {
            return Flux.empty();
        }
        return Mono.fromCallable(() -> {
            List<Integer> results = Wraps.list();
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (Object[] params : batchParams) {
                    for (int i = 0; i < params.length; i++) {
                        ps.setObject(i + 1, params[i]);
                    }
                    ps.addBatch();
                }
                int[] updates = ps.executeBatch();
                for (int update : updates) {
                    results.add(update);
                }
            }
            return results;
        }).flatMapMany(Flux::fromIterable);
    }

    // ==================== 静态辅助方法 ====================

    /**
     * bind Params
     * @param params 参数
     * @param stmt 参数
     * @return 返回值
    */
    private static void bindParams(Statement stmt, Object... params) {
        if (params == null) {
            return;
        }
        for (int i = 0; i < params.length; i++) {
            stmt.bind(i, params[i]);
        }
    }

    @SuppressWarnings("unchecked")
    /**
     * execute Statement
     * @param conn 参数
     * @param params 参数
     * @param sql 字符串
     * @return 返回值
    */
    private static Publisher<Result> executeStatement(Connection conn, String sql, Object[] params) {
        Statement stmt = conn.createStatement(sql);
        bindParams(stmt, params);
        return (Publisher<Result>) (Publisher<?>) stmt.execute();
    }

    /**
     * to Map
     * @param meta 参数
     * @param row 参数
     * @return 返回值
    */
    private Map<String, Object> toMap(Row row, RowMetadata meta) {
        Map<String, Object> rowMap = Wraps.linkedMap();
        for (ColumnMetadata cm : meta.getColumnMetadatas()) {
            String name = cm.getName();
            if (StringUtils.isNotEmpty(name)) {
                rowMap.put(name, row.get(name));
            }
        }
        return rowMap;
    }

    @SuppressWarnings("unchecked")
    private <T> T toObject(Row row, Class<T> rowType) {
        try {
            T instance = newRowInstance(rowType);
            row.getMetadata().getColumnMetadatas().forEach(cm -> {
                String name = cm.getName();
                if (StringUtils.isNotEmpty(name)) {
                    Object value = row.get(name);
                    if (value != null) {
                        putValue(instance, name, value);
                    }
                }
            });
            return instance;
        } catch (Exception e) {
            throw new IllegalStateException("映射行到 " + rowType.getName() + " 失败: " + e.getMessage(), e);
        }
    }

    /**
     * 创建行实例。
     *
     * <p>{@code rowType} 为 {@link java.util.Map} 时直接给可变 {@code LinkedHashMap}——
     * 接口无法反射实例化，旧实现返回 null，Flux 发出 null 会以
     * {@code The iterator returned a null value} 的 NPE 暴露，调用方无法定位。
     * 其它接口/抽象类同样必须显式报错而不是返回 null。</p>
     *
     * @param rowType 行类型
     * @param <T>     行类型
     * @return 行实例（非 null）
     */
    @SuppressWarnings("unchecked")
    private static <T> T newRowInstance(Class<T> rowType) {
        if (java.util.Map.class.isAssignableFrom(rowType)) {
            return (T) new java.util.LinkedHashMap<String, Object>();
        }
        T instance = ReflectUtils.instantiate(rowType);
        if (instance == null) {
            throw new IllegalArgumentException("无法实例化行类型: " + rowType.getName()
                    + "（接口/抽象类请用 Map 或具体类）");
        }
        return instance;
    }

    /**
     * 写入一列的值：Map 行走 put，其余走字段映射。
     *
     * @param instance   行实例
     * @param columnName 列标签
     * @param value      列值
     */
    @SuppressWarnings("unchecked")
    private static void putValue(Object instance, String columnName, Object value) {
        if (instance instanceof java.util.Map) {
            ((java.util.Map<String, Object>) instance).put(columnName, value);
            return;
        }
        setFieldValue(instance, columnName, value);
    }

    /**
     * 设置字段值。
     *
     * <p>委托给 {@link EntityFieldMapper}，与 {@link JdbcEngine}（同步 JDBC 链路）共用同一份
     * 列名匹配规则。早期这里只做「列名原样 + 下划线转驼峰」的精确查找，而 H2 返回的列标签
     * 是全大写（{@code ID}/{@code NAME}），结果是「查询返回了正确的行数，但实体字段全是 null」。</p>
     *
     * @param instance 目标实体实例
     * @param columnName 结果集列标签
     * @param value 列值
     */
    private static void setFieldValue(Object instance, String columnName, Object value) {
        EntityFieldMapper.setFieldValue(instance, columnName, value);
    }

    // ==================== 内部适配器 ====================

    /**
     * 获取指定数据源的 EngineDataSource。
     */
    @SuppressWarnings("unchecked")
    public <T> EngineDataSource<T> getDataSource(String name) {
        ConnectionFactory factory = name == null ? null : r2dbcFactories.get(name);
        DataSource jdbc = name == null ? null : jdbcDataSources.get(name);
        if (factory == null && jdbc == null) {
            return null;
        }
        final Object source = factory != null ? factory : jdbc;
        return new EngineDataSource<T>() {
            @Override public String name() { return name; }
            @Override public T getSource() { return (T) source; }
            @Override public Dialect getDialect() { return dialects.get(name); }
            @Override public String url() { return null; }
            @Override public String username() { return null; }
            @Override public String password() { return null; }
            @Override public EngineDataSource<T> setSource(Object source) {
                throw new UnsupportedOperationException("运行期不支持替换数据源对象，请重新 addDataSource: " + name);
            }
            @Override public EngineDataSource<T> setDialect(Dialect dialect) {
                if (dialect == null) {
                    dialects.remove(name);
                } else {
                    dialects.put(name, dialect);
                }
                return this;
            }
            @Override public int tunnelPort() { return 0; }
            @Override public EngineDataSource<T> setTunnelPort(int tunnelPort) { return this; }
            @Override public void close() {
                if (source instanceof AutoCloseable ac) {
                    try {
                        ac.close();
                    } catch (Exception e) {
                        log.warn("关闭数据源 {} 失败: {}", name, e.getMessage(), e);
                    }
                }
            }
        };
    }

    @SuppressWarnings("unchecked")
    public <T> EngineDataSource<T> getDataSource() {
        return getDataSource(defaultDataSourceName);
    }

    /**
     * 关闭引擎，释放所有资源。
     */
    public void close() {
        for (ConnectionFactory f : r2dbcFactories.values()) {
            if (f instanceof AutoCloseable ac) {
                try {
                    ac.close();
                } catch (Exception e) {
                    log.warn("关闭 R2DBC 连接工厂失败: {}", e.getMessage(), e);
                }
            }
        }
        for (DataSource ds : jdbcDataSources.values()) {
            if (ds instanceof AutoCloseable ac) {
                try {
                    ac.close();
                } catch (Exception e) {
                    log.warn("关闭 JDBC 数据源失败: {}", e.getMessage(), e);
                }
            }
        }
        if (delegate != null) {
            try {
                delegate.close();
            } catch (Exception e) {
                log.warn("关闭委托同步引擎失败: {}", e.getMessage(), e);
            }
        }
        r2dbcFactories.clear();
        jdbcDataSources.clear();
        dialects.clear();
        unifiedDataSource = null;
        defaultDataSourceName = null;
    }

    // ==================== 内部适配器 ====================

    /**
     * R2DBC 引擎适配器，供 Lambda 包装器使用
    */
    private class R2dbcEngineAdapter implements Engine {
        @Override
        public <T> Engine addDataSource(String name, EngineDataSource<T> ds) {
            throw new UnsupportedOperationException();
        }
        @Override
        public <T> Engine store(String name, List<T> data) { throw new UnsupportedOperationException(); }
        @Override
        public Engine setDefaultDataSourceName(String name) {
            JdbcReactorEngine.this.defaultDataSourceName = name;
            return this;
        }
        @Override
        public SqlExecutor getExecutor(String dataSourceName) {
            // 与 ReactorEngine 的路径判定保持一致：R2DBC 工厂优先，无 r2dbc 驱动时走 JDBC 兜底。
            // 早期这里直接取 r2dbcFactories，sqlite 等数据源 Lambda 查询会误报「连接工厂未配置」。
            return JdbcReactorEngine.this.getExecutor(dataSourceName);
        }
        @Override
        public SqlExecutor getExecutor() {
            return JdbcReactorEngine.this.getExecutor();
        }
        @Override
        public <T> EngineDataSource<T> getDataSource(String name) { return JdbcReactorEngine.this.getDataSource(name); }
        @Override
        public <T> EngineDataSource<T> getDataSource() { return JdbcReactorEngine.this.getDataSource(); }
        @Override
        public <T> LambdaQueryWrapper<T> query(Class<T> entityClass) { throw new UnsupportedOperationException(); }
        @Override
        public <T> LambdaUpdateWrapper<T> update(Class<T> entityClass) { throw new UnsupportedOperationException(); }
        @Override
        public <T> LambdaDeleteWrapper<T> delete(Class<T> entityClass) { throw new UnsupportedOperationException(); }
        @Override
        public Dialect getDialect(String dataSourceName) {
            return dialects.get(dataSourceName);
        }
        @Override
        public String getDefaultDataSourceName() {
            return defaultDataSourceName;
        }
        @Override
        public boolean supportsMeta() {
            return false;
        }
        @Override
        public void close() {}
    }

    /**
     * 统一数据源适配器，供多数据源模式的 Lambda 包装器使用
    */
    private class UnifiedEngineAdapter implements Engine {
        private final DataSource ds;
        /**
         * Unified Engine Adapter
         * @param ds 数据源
         * @return 返回值
        */
        UnifiedEngineAdapter(DataSource ds) {
            this.ds = ds;
        }
        @Override
        public <T> Engine addDataSource(String name, EngineDataSource<T> ds) {
            throw new UnsupportedOperationException();
        }
        @Override
        public <T> Engine store(String name, List<T> data) { throw new UnsupportedOperationException(); }
        @Override
        public Engine setDefaultDataSourceName(String name) {
            return this;
        }
        @Override
        public SqlExecutor getExecutor(String dataSourceName) { return new JdbcSqlExecutorWrapper(ds,
                dialects.get(defaultDataSourceName)); }
        @Override
        public SqlExecutor getExecutor() {
            return new JdbcSqlExecutorWrapper(ds, dialects.get(defaultDataSourceName));
        }
        @Override
        public <T> EngineDataSource<T> getDataSource(String name) { return null; }
        @Override
        public <T> EngineDataSource<T> getDataSource() { return null; }
        @Override
        public <T> LambdaQueryWrapper<T> query(Class<T> entityClass) { throw new UnsupportedOperationException(); }
        @Override
        public <T> LambdaUpdateWrapper<T> update(Class<T> entityClass) { throw new UnsupportedOperationException(); }
        @Override
        public <T> LambdaDeleteWrapper<T> delete(Class<T> entityClass) { throw new UnsupportedOperationException(); }
        @Override
        public Dialect getDialect(String dataSourceName) {
            return dialects.get(defaultDataSourceName);
        }
        @Override
        public String getDefaultDataSourceName() {
            return null;
        }
        @Override
        public boolean supportsMeta() {
            return false;
        }
        @Override
        public void close() {}
    }

    /**
     * R2DBC SqlExecutor 包装
    */
    private class R2dbcSqlExecutorWrapper implements SqlExecutor {
        private final ConnectionFactory factory;
        private final Dialect dialect;
        /**
         * R2dbc Sql Executor Wrapper
         * @param dialect 参数
         * @param factory 参数
         * @return 返回值
        */
        R2dbcSqlExecutorWrapper(ConnectionFactory factory, Dialect dialect) {
            this.factory = factory;
            this.dialect = dialect;
        }
        @Override
        public List<Map<String, Object>> query(String sql, Object... params) {
            if (factory == null) {
                throw new IllegalStateException("R2DBC 连接工厂未配置");
            }
            return Mono.from(Flux.usingWhen(Mono.from(factory.create()),
                    conn -> Flux.from(executeStatement(conn, sql, params))
                            .flatMap(r -> Flux.from(r.map(JdbcReactorEngine.this::toMap)))
                            .collectList(),
                    conn -> Mono.from(conn.close()))).block();
        }
        @Override
        public <T> List<T> query(String sql, Class<T> rowType, Object... params) {
            if (factory == null) {
                throw new IllegalStateException("R2DBC 连接工厂未配置");
            }
            return Mono.from(Flux.usingWhen(Mono.from(factory.create()),
                    conn -> Flux.from(executeStatement(conn, sql, params))
                            .flatMap(r -> Flux.from(
                                    r.map((row, meta) -> JdbcReactorEngine.this.toObject(row, rowType))))
                            .collectList(),
                    conn -> Mono.from(conn.close()))).block();
        }
        @Override
        public List<Map<String, Object>> queryPage(String sql,
                com.chua.common.support.lang.datasource.dialect.Pagination pagination, Object... params) {
            long total = 0;
            try {
                // sql 为调用方传入的完整查询语句，本接口语义即执行该 SQL（与 query/execute 一致），此处仅包装为 COUNT 子查询，不引入新的注入面
                String countSql = "SELECT COUNT(*) FROM (" + trimSql(sql) + ") t";
                List<Map<String, Object>> rows = query(countSql, params);
                if (!rows.isEmpty()) {
                    Object val = rows.getFirst().values().iterator().next();
                    if (val instanceof Number n) {
                        total = n.longValue();
                    }
                }
            } catch (Exception e) {
                log.warn("分页 count 查询失败，total 记 0: {}", e.getMessage(), e);
            }
            pagination.setTotal(total);
            if (dialect == null) {
                throw new IllegalStateException("R2DBC 数据源缺少方言注册，无法执行分页查询（分页依赖 Dialect.processSql）");
            }
            String pageSql = dialect.processSql(sql, pagination);
            return query(pageSql, params);
        }
        @Override
        public int execute(String sql, Object... params) {
            if (factory == null) {
                throw new IllegalStateException("R2DBC 连接工厂未配置");
            }
            return Mono.usingWhen(Mono.from(factory.create()),
                    conn -> Flux.from(executeStatement(conn, sql, params))
                            .flatMap(JdbcReactorEngine.this::safeGetRowsUpdated).reduce(0L, Long::sum),
                    conn -> Mono.from(conn.close()))
                    .map((Long l) -> l.intValue()).switchIfEmpty(Mono.just(0)).block();
        }
        @Override
        public int[] batch(String sql, List<Object[]> batchParams) {
            if (factory == null) {
                throw new IllegalStateException("R2DBC 连接工厂未配置");
            }
            List<Integer> results = Mono.usingWhen(Mono.from(factory.create()),
                    conn -> Flux.fromIterable(batchParams)
                            .concatMap(p -> {
                                Statement s = conn.createStatement(sql);
                                bindParams(s, p);
                                return Flux.from(s.execute()).flatMap(JdbcReactorEngine.this::safeGetRowsUpdated)
                                        .reduce(0L,
                                                 Long::sum);
                            })
                            .map((Long l) -> l.intValue()).collectList(),
                    conn -> Mono.from(conn.close())).block();
            return results == null ? new int[0] : results.stream().mapToInt(Integer::intValue).toArray();
        }
        /**
         * trim Sql
         * @param sql 字符串
         * @return 返回值
        */
        private static String trimSql(String sql) {
            if (sql == null) {
                return "";
            }
            String t = sql.trim();
            while (t.endsWith(";")) {
                t = t.substring(0, t.length() - 1).trim();
            }
            return t;
        }
    }

    /**
     * JDBC SqlExecutor 包装
    */
    private class JdbcSqlExecutorWrapper implements SqlExecutor {
        private final DataSource ds;
        private final Dialect dialect;
        /**
         * Jdbc Sql Executor Wrapper
         * @param dialect 参数
         * @param ds 数据源
         * @return 返回值
        */
        JdbcSqlExecutorWrapper(DataSource ds, Dialect dialect) {
            this.ds = ds; this.dialect = dialect;
        }
        @Override
        public List<Map<String, Object>> query(String sql, Object... params) {
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                List<Map<String, Object>> result = Wraps.list();
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    java.sql.ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    while (rs.next()) {
                        Map<String, Object> row = Wraps.linkedMap();
                        for (int i = 1; i <= colCount; i++) {
                            row.put(meta.getColumnLabel(i), rs.getObject(i));
                        }
                        result.add(row);
                    }
                }
                return result;
            } catch (Exception e) { throw new IllegalStateException("查询失败: " + sql, e); }
        }
        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, Class<T> rowType, Object... params) {
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                List<T> result = Wraps.list();
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    java.sql.ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    while (rs.next()) {
                        T instance = newRowInstance(rowType);
                        for (int i = 1; i <= colCount; i++) {
                            String label = meta.getColumnLabel(i);
                            Object value = rs.getObject(i);
                            if (value != null) {
                                putValue(instance, label, value);
                            }
                        }
                        result.add(instance);
                    }
                }
                return result;
            } catch (Exception e) { throw new IllegalStateException("查询失败: " + sql, e); }
        }
        @Override
        public List<Map<String, Object>> queryPage(String sql,
                com.chua.common.support.lang.datasource.dialect.Pagination pagination, Object... params) {
            long total = 0;
            try {
                // sql 为调用方传入的完整查询语句，本接口语义即执行该 SQL（与 query/execute 一致），此处仅包装为 COUNT 子查询，不引入新的注入面
                String countSql = "SELECT COUNT(*) FROM (" + trimSql(sql) + ") t";
                List<Map<String, Object>> rows = query(countSql, params);
                if (!rows.isEmpty()) {
                    Object val = rows.getFirst().values().iterator().next();
                    if (val instanceof Number n) {
                        total = n.longValue();
                    }
                }
            } catch (Exception e) {
                log.warn("分页 count 查询失败，total 记 0: {}", e.getMessage(), e);
            }
            pagination.setTotal(total);
            if (dialect == null) {
                throw new IllegalStateException("数据源缺少方言注册，无法执行分页查询（分页依赖 Dialect.processSql）");
            }
            return query(dialect.processSql(sql, pagination), params);
        }
        @Override
        public int execute(String sql, Object... params) {
        try (java.sql.Connection conn = ds.getConnection();
             java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                return ps.executeUpdate();
            } catch (Exception e) { throw new IllegalStateException("执行失败: " + sql, e); }
        }
        @Override
        public int[] batch(String sql, List<Object[]> batchParams) {
            try (java.sql.Connection conn = ds.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                if (batchParams != null) {
                    for (Object[] p : batchParams) {
                        for (int i = 0; i < p.length; i++) {
                            ps.setObject(i + 1, p[i]);
                        }
                        ps.addBatch();
                    }
                }
                return ps.executeBatch();
            } catch (Exception e) { throw new IllegalStateException("批量执行失败: " + sql, e); }
        }
        /**
         * trim Sql
         * @param sql 字符串
         * @return 返回值
        */
        private static String trimSql(String sql) {
            if (sql == null) {
                return "";
            }
            String t = sql.trim();
            while (t.endsWith(";")) {
                t = t.substring(0, t.length() - 1).trim();
            }
            return t;
        }
    }
}
