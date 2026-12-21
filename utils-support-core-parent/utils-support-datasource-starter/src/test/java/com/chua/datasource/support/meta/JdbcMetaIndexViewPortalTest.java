package com.chua.datasource.support.meta;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.meta.IndexMetadata;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.model.ViewDef;
import com.chua.datasource.support.engine.JdbcEngine;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 通用 JDBC 元数据（索引 / 视图）门户测试。
 *
 * <p><b>门户口径</b>：全部经由调用方真正使用的入口断言——{@code engine.meta().index()}
 * 与 {@code engine.meta().view()}，不 mock 数据库。底座是真实 H2 内存库。</p>
 *
 * <p><b>为什么不用 {@code Engine.create("h2")}</b>：本模块是 h2-starter 的编译依赖，
 * 反过来依赖它会形成 Maven reactor 环（pom 里有明确注释）。因此这里用本模块自己的
 * {@link JdbcEngine} 匿名子类 + H2 驱动（test 作用域，已声明）构造等价底座，
 * 测的正是本模块交付的 {@link JdbcMetaIndex} / {@link JdbcMetaView}。</p>
 *
 * <p><b>断言落在业务结论上</b>：复合索引列顺序、唯一性、删除后读不到、能力位与行为一致。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class JdbcMetaIndexViewPortalTest {

    /**
     * 每个用例独立库名，避免用例间互相污染。
     */
    private String dbName;

    /**
     * 被测引擎。
     */
    private Engine engine;

    /**
     * 建库与被测引擎。
     */
    @BeforeEach
    void setUp() {
        dbName = "meta_" + UUID.randomUUID().toString().replace("-", "");
        engine = new ProbeJdbcEngine();
        engine.addDataSource("default", new ProbeDataSource(dbName));
        engine.meta().table().create("t_probe")
                .column("id", "BIGINT").primaryKey()
                .column("name", "VARCHAR(64)")
                .column("age", "INT")
                .execute();
    }

    /**
     * 释放连接池。
     */
    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    /**
     * 索引：建普通索引与复合唯一索引，读回的列顺序与唯一性必须与创建时一致。
     */
    @Test
    void indexCreateListGetAndDrop() {
        engine.meta().index().onTable("t_probe").create("uk_probe_name_age")
                .columns("name", "age").unique().execute();
        engine.meta().index().onTable("t_probe").create("idx_probe_name").column("name").execute();

        IndexMetadata unique = engine.meta().index().onTable("t_probe").get("uk_probe_name_age");
        assertNotNull(unique, "复合唯一索引必须能读回");
        assertTrue(unique.isUnique(), "声明 unique() 后读回必须仍是唯一索引");
        assertEquals(List.of("name", "age"), unique.getColumns(),
                "复合索引列顺序必须与 ORDINAL_POSITION 一致，不能随机");

        IndexMetadata plain = engine.meta().index().onTable("t_probe").get("idx_probe_name");
        assertNotNull(plain, "普通索引必须能读回");
        assertFalse(plain.isUnique(), "未声明 unique() 的索引不能读成唯一索引");

        assertTrue(engine.meta().index().onTable("t_probe").list().size() >= 2,
                "列表必须同时包含两个自建索引");

        assertTrue(engine.meta().index().onTable("t_probe").drop("idx_probe_name"), "删索引必须成功");
        assertNull(engine.meta().index().onTable("t_probe").get("idx_probe_name"), "删掉后就该读不到");
        assertNotNull(engine.meta().index().onTable("t_probe").get("uk_probe_name_age"),
                "删一个索引不能影响另一个");
    }

    /**
     * 视图：建视图后必须能读到、能列出；删除后读不到。
     *
     * <p>标准 JDBC 元数据不含视图的 SELECT 文本，因此 {@code definition} 允许为 null——
     * 这是能力边界，不是缺陷。</p>
     */
    @Test
    void viewCreateGetListAndDrop() {
        // H2 的 H2V1Dialect 给标识符加双引号（引号内保留小写），故 SELECT 也按同样形式引用
        engine.meta().view().create("v_probe")
                .definition("select \"id\", \"name\" from \"t_probe\"").execute();

        ViewDef view = engine.meta().view("v_probe").get();
        assertNotNull(view, "视图建完必须能读回");
        assertEquals("v_probe", view.getName());

        assertTrue(engine.meta().view().list().stream().anyMatch(v -> "v_probe".equals(v.getName())),
                "视图列表必须包含刚建的视图");

        assertTrue(engine.meta().view("v_probe").drop(), "删视图必须成功");
        assertNull(engine.meta().view("v_probe").get(), "删掉后就该读不到");
    }

    /**
     * 能力位必须与真实行为一致：声明支持的入口不能一调就抛。
     */
    @Test
    void capabilityFlagsMatchBehaviour() {
        assertTrue(engine.meta().supportsIndex(), "已接通用索引实现，能力位必须为 true");
        assertFalse(engine.meta().supportsUser(), "没有用户管理实现，能力位必须为 false");
        assertFalse(engine.meta().supportsTrigger(), "触发器仍是缺口，能力位必须为 false");

        // 声明的能力必须真能调用（不能「声明支持却抛异常」）
        assertNotNull(engine.meta().index(), "supportsIndex=true 时 index() 不能返回 null");

        // 未实现的入口必须给出可读异常，而不是 NPE
        UnsupportedOperationException error = org.junit.jupiter.api.Assertions.assertThrows(
                UnsupportedOperationException.class, () -> engine.meta().user());
        assertTrue(error.getMessage() != null && error.getMessage().contains("用户"),
                "异常文案必须点明哪项能力缺失，实际: " + error.getMessage());
    }

    /**
     * 探针用 JDBC 引擎：覆写 {@code meta()} 直接给出「通用实现」组合。
     *
     * <p>真实宿主里这一步由方言 SPI 完成（如 h2-starter 的 {@code H2MetaData} 登记为
     * {@code h2}）。本模块是 h2-starter 的编译依赖，不能反向依赖它，所以这里显式
     * 组装同一套通用实现——被测的正是 {@link JdbcMetaIndex} / {@link JdbcMetaView}。</p>
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class ProbeJdbcEngine extends JdbcEngine {

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaData meta() {
            return new ProbeMetaData(this);
        }
    }

    /**
     * 探针用元数据入口：表/索引/视图都走通用实现，用户/权限/触发器等保持「不支持」。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class ProbeMetaData extends AbstractMetaData {

        /**
         * 构造元数据入口。
         *
         * @param engine 引擎
         */
        private ProbeMetaData(Engine engine) {
            super(engine);
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaTable table() {
            return new JdbcMetaTable(this, engine);
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaTable table(String tableName) {
            return new JdbcMetaTable(this, engine, tableName);
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaIndex index() {
            return new JdbcMetaIndex(this, engine);
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaIndex index(String indexName) {
            return new JdbcMetaIndex(this, engine, indexName);
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaView view() {
            return new JdbcMetaView(this, engine);
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaView view(String viewName) {
            return new JdbcMetaView(this, engine, viewName);
        }

        @Override
        public boolean supportsIndex() {
            return true;
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaTrigger trigger() {
            throw new UnsupportedOperationException("当前引擎未提供触发器元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaTrigger trigger(String triggerName) {
            throw new UnsupportedOperationException("当前引擎未提供触发器元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaProcedure procedure() {
            throw new UnsupportedOperationException("当前引擎未提供存储过程元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaProcedure procedure(String procedureName) {
            throw new UnsupportedOperationException("当前引擎未提供存储过程元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaForeignKey fk() {
            throw new UnsupportedOperationException("当前引擎未提供外键元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaForeignKey fk(String fkName) {
            throw new UnsupportedOperationException("当前引擎未提供外键元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaUser user() {
            throw new UnsupportedOperationException("当前引擎未提供用户元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaPermission permission() {
            throw new UnsupportedOperationException("当前引擎未提供权限元数据能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaSearch search() {
            throw new UnsupportedOperationException("当前引擎未提供搜索索引能力");
        }

        @Override
        public com.chua.common.support.lang.datasource.meta.MetaSearch search(String indexName) {
            throw new UnsupportedOperationException("当前引擎未提供搜索索引能力");
        }
    }

    /**
     * 探针用数据源：H2 内存库，声明 H2 方言（决定标识符引用规则）。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class ProbeDataSource implements EngineDataSource<HikariDataSource> {

        /**
         * 连接池。
         */
        private final HikariDataSource dataSource;

        /**
         * 构造数据源。
         *
         * @param dbName 库名
         */
        private ProbeDataSource(String dbName) {
            HikariDataSource ds = new HikariDataSource();
            ds.setJdbcUrl("jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1");
            ds.setDriverClassName("org.h2.Driver");
            ds.setMaximumPoolSize(2);
            this.dataSource = ds;
        }

        @Override
        public String name() {
            return "default";
        }

        @Override
        public HikariDataSource getSource() {
            return dataSource;
        }

        @Override
        public EngineDataSource<HikariDataSource> setSource(Object source) {
            throw new UnsupportedOperationException("测试数据源不支持运行期替换");
        }

        @Override
        public Dialect getDialect() {
            // h2 方言在 h2-starter 里，本模块不能反向依赖；用协议名声明方言即可
            return Dialect.getExtension("h2");
        }

        @Override
        public EngineDataSource<HikariDataSource> setDialect(Dialect dialect) {
            return this;
        }

        @Override
        public String url() {
            return dataSource.getJdbcUrl();
        }

        @Override
        public String username() {
            return dataSource.getUsername();
        }

        @Override
        public String password() {
            return dataSource.getPassword();
        }

        @Override
        public void close() {
            dataSource.close();
        }
    }
}
