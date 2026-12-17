package com.chua.common.support.config.loader;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * 基于数据引擎（{@link Engine}）的配置保存/加载器。
 *
 * <p>把配置字节落到引擎内的键值表，适用于任意支持 SQL 的引擎：JDBC 方言
 * （mysql / postgresql / sqlserver / h2 / sqlite 等）以及支持 SQL 的其它引擎。
 * 表结构在首次读写时惰性创建（{@code CREATE TABLE IF NOT EXISTS}），
 * 列类型按当前引擎方言的
 * {@link Dialect#getTypeName(int, long, int, int)} 生成，不写死某个数据库产品。</p>
 *
 * <p><b>为什么按块存储</b>：不同数据库对 CLOB/BLOB 的 JDBC 映射不一致，
 * 有的驱动返回 {@code Clob}/{@code Blob} 句柄，连接关闭后无法再读；
 * 本实现把内容切成不超过 {@value #CHUNK_SIZE} 字节的块写入
 * {@code VARBINARY} 列（各驱动都直接返回 {@code byte[]}），
 * 因此不需要按数据库产品分支，也不受单列文本长度上限约束。</p>
 *
 * <p>配置项映射：配置 {@code key} 为主键，{@code basePath} 作为键前缀；
 * {@code endpoint} 为 JDBC URL 时自动挂载数据源，{@code username} / {@code password}
 * 为数据库账号；{@code provider} 为引擎 SPI 名（缺省从 JDBC URL 的协议推导，
 * 如 {@code jdbc:mysql://...} 得到 {@code mysql}）。</p>
 *
 * <p>SPI 名 {@code engine}；也可以通过构造函数直接接管调用方已经创建的
 * {@link Engine}（此时本类不负责关闭它）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see ConfigSaveOrLoader
 * @see FileStorageConfigSaveOrLoader
 */
@Spi("engine")
public class EngineConfigSaveOrLoader extends AbstractConfigSaveOrLoader {

    /**
     * 缺省配置表名
     */
    public static final String DEFAULT_TABLE = "sys_config_store";

    /**
     * 配置键列
     */
    static final String KEY_COLUMN = "config_key";

    /**
     * 块序号列
     */
    static final String CHUNK_COLUMN = "chunk_no";

    /**
     * 块内容列
     */
    static final String VALUE_COLUMN = "chunk_value";

    /**
     * 单块最大字节数（取各数据库 VARBINARY/RAW 列的最小通用容量）
     */
    static final int CHUNK_SIZE = 255;

    /**
     * 配置键最大长度
     */
    private static final int KEY_MAX_LENGTH = 255;

    /**
     * 缺省数据源名
     */
    private static final String DEFAULT_DATA_SOURCE = "default";

    /**
     * 数据引擎
     */
    private final Engine engine;

    /**
     * 是否由本实例创建 {@link #engine}（只有自建实例才在 {@link #close()} 中关闭）
     */
    private final boolean ownsEngine;

    /**
     * 配置表名
     */
    private final String tableName;

    /**
     * 键前缀
     */
    private final String basePath;

    /**
     * 建表是否已完成（懒执行，避免构造期即触碰存储）
     */
    private volatile boolean tableReady;

    /**
     * 按配置创建数据引擎。
     *
     * @param setting 配置（可空，空值使用默认配置）
     */
    public EngineConfigSaveOrLoader(ConfigSaveLoadSetting setting) {
        this(setting, createEngine(setting), true, DEFAULT_TABLE);
    }

    /**
     * 直接接管调用方已有的数据引擎。
     *
     * <p>本类不关闭注入的引擎，生命周期由调用方管理。</p>
     *
     * @param engine 数据引擎，不可为空
     */
    public EngineConfigSaveOrLoader(Engine engine) {
        this(null, engine, false, DEFAULT_TABLE);
    }

    /**
     * 直接接管调用方已有的数据引擎，并指定配置表名。
     *
     * @param engine    数据引擎，不可为空
     * @param tableName 配置表名（只允许字母、数字与下划线）
     */
    public EngineConfigSaveOrLoader(Engine engine, String tableName) {
        this(null, engine, false, tableName);
    }

    /**
     * 创建数据引擎配置保存/加载器。
     *
     * @param setting    配置，可空
     * @param engine     数据引擎，不可为空
     * @param ownsEngine 是否由本实例负责关闭引擎
     * @param tableName  配置表名
     */
    private EngineConfigSaveOrLoader(ConfigSaveLoadSetting setting, Engine engine,
                                     boolean ownsEngine, String tableName) {
        super(setting);
        if (engine == null) {
            throw new IllegalArgumentException("engine must not be null");
        }
        this.engine = engine;
        this.ownsEngine = ownsEngine;
        this.tableName = requireTableName(tableName);
        this.basePath = this.setting.getBasePath();
    }

    /**
     * 通过 SPI 按 provider 创建数据引擎，并在 endpoint 为 JDBC URL 时挂载数据源。
     *
     * @param setting 配置，可空
     * @return 引擎实例（非空）
     * @throws IllegalArgumentException 引擎名未注册或无法推导时抛出
     */
    private static Engine createEngine(ConfigSaveLoadSetting setting) {
        ConfigSaveLoadSetting actual = setting == null ? ConfigSaveLoadSetting.builder().build() : setting;
        String endpoint = actual.getEndpoint();
        String provider = actual.getProvider();
        if (StringUtils.isBlank(provider) && isJdbcUrl(endpoint)) {
            provider = jdbcProtocol(endpoint);
        }
        if (StringUtils.isBlank(provider)) {
            throw new IllegalArgumentException("引擎配置必须指定 provider（如 h2 / sqlite / mysql），"
                    + "或提供 jdbc: 端点以便按协议推导");
        }
        String name = provider.trim();
        Engine engine = ServiceProvider.of(Engine.class).getNewExtension(name);
        if (engine == null) {
            engine = ServiceProvider.of(Engine.class).getExtension(name);
        }
        if (engine == null) {
            throw new IllegalArgumentException("未注册的引擎实现: " + name
                    + "，已注册: " + ServiceProvider.of(Engine.class).getExtensions());
        }
        if (isJdbcUrl(endpoint)) {
            try {
                engine.addDataSource(DEFAULT_DATA_SOURCE, new ConfigJdbcDataSource(
                        DEFAULT_DATA_SOURCE, endpoint, actual.getUsername(), actual.getPassword()));
            } catch (UnsupportedOperationException e) {
                throw new IllegalArgumentException("引擎 " + name + " 不支持挂载 JDBC 数据源", e);
            }
        }
        return engine;
    }

    /**
     * 校验表名（只允许字母、数字与下划线，避免拼接出非法/注入语句）。
     *
     * @param tableName 表名，空值回落 {@link #DEFAULT_TABLE}
     * @return 合法表名
     */
    private static String requireTableName(String tableName) {
        String value = StringUtils.isBlank(tableName) ? DEFAULT_TABLE : tableName.trim();
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("配置表名非法: " + tableName
                    + "（只允许字母、数字与下划线）");
        }
        return value;
    }

    /**
     * 判断是否为 JDBC URL。
     *
     * @param value 待判断值
     * @return 以 {@code jdbc:} 开头返回 true
     */
    private static boolean isJdbcUrl(String value) {
        return value != null && value.regionMatches(true, 0, "jdbc:", 0, 5);
    }

    /**
     * 从 JDBC URL 提取协议（如 {@code jdbc:mysql://...} → {@code mysql}）。
     *
     * @param url JDBC URL
     * @return 协议名；无法解析时返回空串
     */
    private static String jdbcProtocol(String url) {
        String body = url.substring(5);
        int index = body.indexOf(':');
        String protocol = index < 0 ? body : body.substring(0, index);
        protocol = protocol.trim().toLowerCase(Locale.ROOT);
        return protocol.isEmpty() ? "" : protocol;
    }

    /**
     * 把配置键解析为表内键（前缀 + 键）。
     *
     * @param key 已规范化的配置键
     * @return 最终存储键
     */
    private String storeKey(String key) {
        String value = StringUtils.isBlank(basePath) ? key : joinPath(basePath, key);
        if (value.length() > KEY_MAX_LENGTH) {
            throw new IllegalArgumentException("config key too long (max " + KEY_MAX_LENGTH + "): " + value);
        }
        return value;
    }

    /**
     * 惰性建表（幂等）。
     */
    private void ensureTable() {
        if (tableReady) {
            return;
        }
        synchronized (this) {
            if (tableReady) {
                return;
            }
            if (!engine.supportsSql()) {
                throw new IllegalStateException("引擎不支持 SQL，无法作为配置存储: "
                        + engine.getClass().getName());
            }
            String sql = "CREATE TABLE IF NOT EXISTS " + tableName + " ("
                    + KEY_COLUMN + " " + typeName(Types.VARCHAR, KEY_MAX_LENGTH) + " NOT NULL, "
                    + CHUNK_COLUMN + " " + typeName(Types.INTEGER, 0) + " NOT NULL, "
                    + VALUE_COLUMN + " " + typeName(Types.VARBINARY, CHUNK_SIZE) + ", "
                    + "PRIMARY KEY (" + KEY_COLUMN + ", " + CHUNK_COLUMN + "))";
            try {
                engine.executeSql(sql);
            } catch (RuntimeException e) {
                throw new IllegalStateException("配置表初始化失败: " + tableName, e);
            }
            tableReady = true;
        }
    }

    /**
     * 按当前方言生成列类型；无方言或方言不支持时回落标准类型。
     *
     * @param jdbcType JDBC 类型码
     * @param length   长度
     * @return 列类型文本
     */
    private String typeName(int jdbcType, long length) {
        Dialect dialect = null;
        try {
            dialect = engine.getDialect();
        } catch (RuntimeException ignored) {
            // 非 SQL 引擎或默认数据源未设置时没有方言，走标准类型兜底
        }
        if (dialect != null) {
            try {
                return dialect.getTypeName(jdbcType, length, 0, 0);
            } catch (RuntimeException ignored) {
                // 方言未定义该类型时回落标准类型
            }
        }
        return switch (jdbcType) {
            case Types.INTEGER -> "INTEGER";
            case Types.VARBINARY -> "VARBINARY(" + length + ")";
            default -> "VARCHAR(" + length + ")";
        };
    }

    /**
     * 保存配置字节：先清掉旧块，再按 {@value #CHUNK_SIZE} 字节分块写入。
     *
     * <p>保存与删除在实例内串行，避免同一 loader 并发写同一键时出现重复块。</p>
     */
    @Override
    public synchronized ConfigSaveResult saveBytes(String key, byte[] content) {
        String normalizedKey = normalizeKey(key);
        byte[] bytes = content == null ? new byte[0] : content;
        try {
            ensureTable();
            String storeKey = storeKey(normalizedKey);
            engine.executeSql("DELETE FROM " + tableName + " WHERE " + KEY_COLUMN + " = ?", storeKey);
            int chunks = Math.max(1, (bytes.length + CHUNK_SIZE - 1) / CHUNK_SIZE);
            for (int i = 0; i < chunks; i++) {
                int from = i * CHUNK_SIZE;
                int to = Math.min(bytes.length, from + CHUNK_SIZE);
                engine.executeSql("INSERT INTO " + tableName
                                + " (" + KEY_COLUMN + ", " + CHUNK_COLUMN + ", " + VALUE_COLUMN + ")"
                                + " VALUES (?, ?, ?)",
                        storeKey, i, Arrays.copyOfRange(bytes, from, to));
            }
            return success(normalizedKey, tableName + "." + storeKey, bytes.length);
        } catch (RuntimeException e) {
            return failure(normalizedKey, e.getMessage());
        }
    }

    /**
     * 加载配置字节；行不存在时返回空。
     */
    @Override
    public Optional<byte[]> loadBytes(String key) {
        String normalizedKey = normalizeKey(key);
        try {
            ensureTable();
            List<Map<String, Object>> rows = engine.querySql("SELECT " + CHUNK_COLUMN + ", " + VALUE_COLUMN
                    + " FROM " + tableName + " WHERE " + KEY_COLUMN + " = ? ORDER BY " + CHUNK_COLUMN,
                    storeKey(normalizedKey));
            if (rows == null || rows.isEmpty()) {
                return Optional.empty();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (Map<String, Object> row : rows) {
                out.writeBytes(chunkBytes(columnValue(row, VALUE_COLUMN)));
            }
            return Optional.of(out.toByteArray());
        } catch (RuntimeException e) {
            throw new IllegalStateException("Failed to load config: " + normalizedKey, e);
        }
    }

    /**
     * 删除配置的全部块。
     */
    @Override
    public synchronized boolean delete(String key) {
        String normalizedKey = normalizeKey(key);
        try {
            ensureTable();
            return engine.executeSql("DELETE FROM " + tableName
                    + " WHERE " + KEY_COLUMN + " = ?", storeKey(normalizedKey)) > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 关闭由本实例创建的引擎；注入的引擎由调用方负责关闭。
     */
    @Override
    public void close() {
        if (!ownsEngine) {
            return;
        }
        try {
            engine.close();
        } catch (Exception e) {
            // 关闭失败不影响已完成的保存/加载结果
        }
    }

    /**
     * 把结果集列值还原为字节（列类型为 VARBINARY 时驱动直接返回 byte[]）。
     *
     * @param value 列值
     * @return 字节；null 返回空数组
     */
    private static byte[] chunkBytes(Object value) {
        if (value == null) {
            return new byte[0];
        }
        if (value instanceof byte[] bytes) {
            return bytes;
        }
        return value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * 从结果行取指定列，兼容不同数据库的列标签大小写。
     *
     * @param row    查询结果行
     * @param column 列名
     * @return 列值；缺失返回 null
     */
    private static Object columnValue(Map<String, Object> row, String column) {
        if (row == null) {
            return null;
        }
        Object value = row.get(column);
        if (value == null) {
            value = row.get(column.toUpperCase(Locale.ROOT));
        }
        if (value == null && row.size() == 1) {
            value = row.values().iterator().next();
        }
        return value;
    }

    /**
     * 由 JDBC URL 直接建连的数据源（不池化，单次配置读写足够）。
     */
    private static final class ConfigJdbcDataSource implements EngineDataSource<DataSource> {

        /**
         * 数据源名
         */
        private final String name;
        /**
         * 底层数据源
         */
        private final DataSource source;
        /**
         * 方言
         */
        private final Dialect dialect;
        /**
         * JDBC URL
         */
        private final String url;
        /**
         * 用户名
         */
        private final String username;
        /**
         * 密码
         */
        private final String password;

        /**
         * 创建数据源包装。
         *
         * @param name     数据源名
         * @param url      JDBC URL
         * @param username 用户名
         * @param password 密码
         */
        ConfigJdbcDataSource(String name, String url, String username, String password) {
            this.name = name;
            this.url = url;
            this.username = username;
            this.password = password;
            this.source = new DriverManagerDataSource(url, username, password);
            this.dialect = resolveDialect(url);
        }

        /**
         * 按 JDBC 协议解析方言，未安装对应方言实现时返回 null（引擎按仅 SQL 能力处理）。
         *
         * @param url JDBC URL
         * @return 方言或 null
         */
        private static Dialect resolveDialect(String url) {
            String protocol = jdbcProtocol(url);
            if (protocol.isEmpty()) {
                return null;
            }
            try {
                return Dialect.getExtension(protocol);
            } catch (RuntimeException e) {
                return null;
            }
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public DataSource getSource() {
            return source;
        }

        @Override
        public EngineDataSource<DataSource> setSource(Object source) {
            throw new UnsupportedOperationException("连接信息由 URL/账号决定，请重新创建数据源");
        }

        @Override
        public Dialect getDialect() {
            return dialect;
        }

        @Override
        public EngineDataSource<DataSource> setDialect(Dialect dialect) {
            throw new UnsupportedOperationException("方言由 URL 协议决定，请重新创建数据源");
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public String username() {
            return username;
        }

        @Override
        public String password() {
            return password;
        }
    }

    /**
     * 基于 {@link DriverManager} 的简单数据源实现（调用 {@code getConnection} 时建连）。
     */
    private static final class DriverManagerDataSource implements DataSource {

        /**
         * JDBC URL
         */
        private final String url;
        /**
         * 用户名
         */
        private final String username;
        /**
         * 密码
         */
        private final String password;

        /**
         * 创建数据源。
         *
         * @param url      JDBC URL
         * @param username 用户名
         * @param password 密码
         */
        DriverManagerDataSource(String url, String username, String password) {
            this.url = url;
            this.username = username;
            this.password = password;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return StringUtils.isBlank(username)
                    ? DriverManager.getConnection(url)
                    : DriverManager.getConnection(url, username, password);
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return DriverManager.getConnection(url, username, password);
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
            // 由 DriverManager 统一管理
        }

        @Override
        public void setLoginTimeout(int seconds) {
            DriverManager.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() {
            return DriverManager.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface != null && iface.isInstance(this)) {
                return (T) this;
            }
            throw new SQLException("not a wrapper for " + iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return iface != null && iface.isInstance(this);
        }
    }
}
