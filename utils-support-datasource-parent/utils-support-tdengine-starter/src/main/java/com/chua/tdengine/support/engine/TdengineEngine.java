package com.chua.tdengine.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datasource.support.engine.JdbcEngine;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;

/**
 * TDengine 引擎（{@link Engine} SPI，别名 {@code tdengine}）。
 *
 * <p>继承 {@link JdbcEngine}：查询、分页、计数、元数据全部复用父类实现，
 * 本类只负责把 TDengine 的连接参数拼成 JDBC URL 并建连接池。</p>
 *
 * <h2>连接方式</h2>
 * <ul>
 *   <li><b>REST</b>（推荐，无本地客户端依赖）：{@code jdbc:TAOS-RS://host:6041/db}，
 *       默认端口 {@value #DEFAULT_REST_PORT}；</li>
 *   <li><b>native</b>：{@code jdbc:TAOS://host:6030/db}，需要客户端原生库。</li>
 * </ul>
 *
 * <h2>驱动不在本模块声明</h2>
 * <p>数据库驱动属于部署决定：宿主/部署壳以 {@code runtime} 引入
 * {@code com.taosdata.jdbc:taos-jdbcdriver}。本类只拼 URL 字符串、不 import 驱动类，
 * 因此缺少驱动时编译不受影响，首次建连才会报 {@code No suitable driver}。</p>
 *
 * <p><b>未实测</b>：本机没有 TDengine 实例，建连与查询的真实链路未联调。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("tdengine")
public class TdengineEngine extends JdbcEngine {

    /**
     * REST 协议默认端口
     */
    public static final int DEFAULT_REST_PORT = 6041;

    /**
     * native 协议默认端口
     */
    public static final int DEFAULT_NATIVE_PORT = 6030;

    /**
     * 添加 TDengine 数据源（REST 协议，默认 6041 端口）。
     *
     * @param name     数据源名称
     * @param host     主机地址
     * @param port     端口号（传 0 使用默认 6041）
     * @param database 数据库名
     * @param username 用户名
     * @param password 密码
     * @return 当前引擎实例
     */
    public Engine addDataSource(String name, String host, int port, String database,
                                String username, String password) {
        int actualPort = port > 0 ? port : DEFAULT_REST_PORT;
        return addDataSource(name, "jdbc:TAOS-RS://" + host + ":" + actualPort + "/" + database,
                username, password);
    }

    /**
     * 添加 TDengine 数据源（直接给完整 JDBC URL）。
     *
     * @param name     数据源名称
     * @param jdbcUrl  完整的 {@code jdbc:TAOS://} 或 {@code jdbc:TAOS-RS://} 地址
     * @param username 用户名
     * @param password 密码
     * @return 当前引擎实例
     */
    public Engine addDataSource(String name, String jdbcUrl, String username, String password) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("TDengine JDBC URL 不能为空");
        }
        if (!jdbcUrl.startsWith("jdbc:TAOS")) {
            throw new IllegalArgumentException("TDengine JDBC URL 必须以 jdbc:TAOS 开头: " + jdbcUrl);
        }
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(jdbcUrl.trim());
        ds.setUsername(username);
        ds.setPassword(password);
        ds.setMaximumPoolSize(10);
        ds.setPoolName("tdengine-" + name);
        return addDataSource(name, new TdengineDataSource(name, ds, jdbcUrl.trim()));
    }

    /**
     * TDengine 数据源封装：持有 HikariCP 连接池与方言。
     */
    private static final class TdengineDataSource implements EngineDataSource<HikariDataSource> {

        private final String name;
        private final HikariDataSource source;
        private final String url;
        private Dialect dialect = Dialect.require("tdengine");

        TdengineDataSource(String name, HikariDataSource source, String url) {
            this.name = name;
            this.source = source;
            this.url = url;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public HikariDataSource getSource() {
            return source;
        }

        @Override
        public EngineDataSource<HikariDataSource> setSource(Object value) {
            throw new UnsupportedOperationException("运行期不支持替换 TDengine 数据源，请重新 addDataSource");
        }

        @Override
        public Dialect getDialect() {
            return dialect;
        }

        @Override
        public EngineDataSource<HikariDataSource> setDialect(Dialect value) {
            if (value != null) {
                this.dialect = value;
            }
            return this;
        }

        @Override
        public int tunnelPort() {
            return 0;
        }

        @Override
        public EngineDataSource<HikariDataSource> setTunnelPort(int tunnelPort) {
            return this;
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public String username() {
            return source.getUsername();
        }

        @Override
        public String password() {
            return source.getPassword();
        }

        /**
         * 关闭连接池：数据源与引擎同生命周期。
         */
        @Override
        public void close() {
            source.close();
        }
    }
}