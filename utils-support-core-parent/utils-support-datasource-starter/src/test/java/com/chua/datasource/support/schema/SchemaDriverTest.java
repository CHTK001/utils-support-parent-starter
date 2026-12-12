package com.chua.datasource.support.schema;

import com.chua.common.support.lang.datasource.schema.SchemaDriver;
import com.chua.common.support.lang.datasource.schema.SchemaDriverContext;
import com.chua.common.support.spi.ServiceProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SchemaDriver} 门户测试：entity 驱动对 H2 内存库的真实建表。
 *
 * <p>门户入口 = SPI 按名 {@code entity} 取实现后 {@code migrate(context)}
 * （上下文需真实 {@link javax.sql.DataSource}，本测试用 H2 内存库自证，不 mock）。
 * 断言落在业务结论上：注册表、驱动名、首次建表计数 1 且元数据含期望表与列、
 * 重复 migrate 幂等计数 0、空实体列表计数 0、缺数据源显式拒绝。</p>
 *
 * <p>注：实体类用非保留字表名 {@code AppUser}（{@code user} 是 H2 保留字，
 * 无引号 DDL 会语法错误）——这是测试数据口径，不是产品缺陷。</p>
 */
class SchemaDriverTest {

    public static class AppUser {
        public Long id;
        public String userName;
        public Integer age;
    }

    private static JdbcDataSource dataSource(String name) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1");
        return dataSource;
    }

    private static SchemaDriver driver() {
        SchemaDriver driver = ServiceProvider.of(SchemaDriver.class).getExtension("entity");
        assertNotNull(driver, "entity 驱动必须可 SPI 取到");
        return driver;
    }

    @Test
    void entityDriverIsRegistered() {
        Set<String> names = ServiceProvider.of(SchemaDriver.class).getExtensions();
        assertTrue(names.contains("ENTITY"), "注册表必须含 ENTITY，实际 " + names);
        assertEquals("entity", driver().name());
    }

    @Test
    void migrateCreatesTableAndIsIdempotent() throws Exception {
        JdbcDataSource dataSource = dataSource("schema-driver-test");
        SchemaDriver driver = driver();
        int created = driver.migrate(new SchemaDriverContext().setDataSource(dataSource)
                .setProtocol("h2").setEntityClasses(List.of(AppUser.class)));
        assertEquals(1, created, "首次 migrate 必须恰好建 1 张表");

        List<String> columns = new ArrayList<>();
        boolean foundTable = false;
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            try (ResultSet tables = metaData.getTables(null, "PUBLIC", "APP_USER", new String[]{"TABLE"})) {
                foundTable = tables.next();
            }
            try (ResultSet cols = metaData.getColumns(null, "PUBLIC", "APP_USER", null)) {
                while (cols.next()) {
                    columns.add(cols.getString("COLUMN_NAME"));
                }
            }
        }
        assertTrue(foundTable, "APP_USER 表必须真实存在于 H2 元数据");
        assertTrue(columns.contains("ID"), "必须含 id 列，实际 " + columns);
        assertTrue(columns.contains("USER_NAME"), "驼峰字段必须转下划线列名，实际 " + columns);
        assertTrue(columns.contains("AGE"), "必须含 age 列，实际 " + columns);

        int again = driver.migrate(new SchemaDriverContext().setDataSource(dataSource)
                .setProtocol("h2").setEntityClasses(List.of(AppUser.class)));
        assertEquals(0, again, "表已存在时重复 migrate 必须幂等（0 张新建），不得报错或重建");
    }

    @Test
    void emptyEntitiesAndMissingDataSource() {
        SchemaDriver driver = driver();
        JdbcDataSource dataSource = dataSource("schema-driver-empty");
        assertEquals(0, driver.migrate(new SchemaDriverContext().setDataSource(dataSource)
                .setProtocol("h2").setEntityClasses(List.of())),
                "空实体列表必须建 0 张表()");
        assertThrows(IllegalArgumentException.class,
                () -> driver.migrate(new SchemaDriverContext().setEntityClasses(List.of(AppUser.class))),
                "缺数据源必须显式拒绝");
    }
}
