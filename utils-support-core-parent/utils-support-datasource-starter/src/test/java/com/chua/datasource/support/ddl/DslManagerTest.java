package com.chua.datasource.support.ddl;

import com.chua.common.support.lang.datasource.engine.ddl.DslManager;
import com.chua.common.support.lang.datasource.table.TableDef;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.dialect.H2V1Dialect;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DslManager} 门户测试：默认 JDBC 实现的真实 H2 读结构与 DDL 生成。
 *
 * <p>门户入口 = SPI 按名取 {@code default} 实现，再经契约的感知接口注入
 * {@code DataSource}/{@code Dialect}（框架 {@code Engine#ddl()} 的注入方式），
 * 用 H2 内存库真建表 app_note 后断言业务结论：注册表、缺失上下文时
 * {@code requireContext} 显式拒绝、listTables/getTable 读回真实列与主键、
 * 不存在的表回 {@code null}、create/rename/copy 三条 DDL 均由方言生成。</p>
 */
class DslManagerTest {

    private DataSource dataSource;

    @BeforeEach
    void createRealH2Table() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:dsltest-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        dataSource = ds;
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE app_note (id INT PRIMARY KEY, title VARCHAR(64) NOT NULL, price DOUBLE)");
        }
    }

    private DefaultDslManager manager() {
        DefaultDslManager manager = new DefaultDslManager();
        manager.setDataSource(dataSource);
        manager.setDialect(new H2V1Dialect());
        return manager;
    }

    private static DataSource brokenDataSource() {
        return new DataSource() {
            @Override
            public Connection getConnection() {
                throw new IllegalStateException("probe-no-conn");
            }

            @Override
            public Connection getConnection(String username, String password) {
                throw new IllegalStateException("probe-no-conn");
            }

            @Override
            public PrintWriter getLogWriter() {
                return null;
            }

            @Override
            public void setLogWriter(PrintWriter out) {
            }

            @Override
            public void setLoginTimeout(int seconds) {
            }

            @Override
            public int getLoginTimeout() {
                return 0;
            }

            @Override
            public Logger getParentLogger() {
                return Logger.getGlobal();
            }

            @Override
            public <T> T unwrap(Class<T> iface) throws SQLException {
                throw new SQLException("no unwrap");
            }

            @Override
            public boolean isWrapperFor(Class<?> iface) {
                return false;
            }
        };
    }

    @Test
    void defaultManagerIsRegistered() {
        Set<String> names = ServiceProvider.of(DslManager.class).getExtensions();
        assertTrue(names.contains("DEFAULT"), "注册表必须含 DEFAULT，实际 " + names);
        DslManager manager = ServiceProvider.of(DslManager.class).getExtension("default");
        assertNotNull(manager);
        assertEquals(DefaultDslManager.class, manager.getClass());
        assertEquals("default", manager.type());
        assertNull(ServiceProvider.of(DslManager.class).getExtension("no-such-dsl"),
                "未知实现必须返回 null");
    }

    @Test
    void missingContextIsRejectedExplicitly() {
        DefaultDslManager bare = new DefaultDslManager();
        IllegalStateException noDs = assertThrows(IllegalStateException.class, bare::requireContext,
                "未注入 DataSource 时必须显式拒绝");
        assertTrue(noDs.getMessage().contains("DataSource"),
                "拒绝信息必须点名缺失项，实际 " + noDs.getMessage());

        bare.setDataSource(brokenDataSource());
        IllegalStateException noDialect = assertThrows(IllegalStateException.class, bare::requireContext,
                "未注入 Dialect 时必须显式拒绝");
        assertTrue(noDialect.getMessage().contains("Dialect"),
                "拒绝信息必须点名缺失项，实际 " + noDialect.getMessage());
    }

    @Test
    void readsRealTableStructureFromH2() {
        DefaultDslManager manager = manager();
        List<TableDef> tables = manager.listTables(null, "PUBLIC");
        assertEquals(1, tables.size(), "PUBLIC 下必须只有 app_note 一张业务表");
        assertEquals("APP_NOTE", tables.get(0).getName());

        TableDef def = manager.getTable(null, "PUBLIC", "APP_NOTE");
        assertNotNull(def);
        assertEquals("APP_NOTE", def.getName());
        assertEquals(3, def.getColumns().size(), "三列必须全读回");
        assertEquals("ID", def.getColumns().get(0).getName());
        assertEquals(List.of("ID"), List.of(def.getPrimaryKeys()), "主键必须为 ID");

        assertNull(manager.getTable(null, "PUBLIC", "NO_SUCH_TABLE"),
                "不存在的表必须回 null，不得抛异常或伪造结构");
    }

    @Test
    void ddlGenerationUsesDialect() {
        DefaultDslManager manager = manager();
        String create = manager.createTableDDL(null, "PUBLIC", "APP_NOTE");
        assertTrue(create.toLowerCase().contains("create table \"public\".\"app_note\""),
                "CREATE TABLE 必须由方言渲染，实际 " + create);
        assertTrue(create.contains("\"TITLE\""), "建表 DDL 必须含真实列，实际 " + create);

        String rename = manager.renameTable("PUBLIC", "APP_NOTE", "APP_NOTE2");
        assertTrue(rename.toLowerCase().contains("rename table \"app_note\" to \"app_note2\""),
                "RENAME 必须由方言渲染，实际 " + rename);

        String copy = manager.copyTableStructure("PUBLIC", "APP_NOTE", "APP_NOTE_COPY");
        assertTrue(copy.toUpperCase().contains("CREATE TABLE \"APP_NOTE_COPY\" AS SELECT * FROM \"APP_NOTE\" WHERE 1=0"),
                "复制结构必须只拷贝结构不拷贝数据，实际 " + copy);
    }
}
