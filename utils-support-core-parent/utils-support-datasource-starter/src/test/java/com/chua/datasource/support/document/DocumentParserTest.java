package com.chua.datasource.support.document;

import com.chua.common.support.lang.document.DocumentConfig;
import com.chua.common.support.lang.document.DocumentData;
import com.chua.common.support.lang.document.DocumentParser;
import com.chua.common.support.lang.document.TableData;
import com.chua.common.support.spi.ServiceProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DocumentParser} 门户测试：database（H2 元数据）与 swagger 双别名。
 *
 * <p>门户入口 = {@link DocumentParser#create(String)}（SPI 按名取实现）后
 * {@code parse(config)}。database 实现经 JDBC 元数据读真实库：用 H2 内存库造
 * 一张业务表并以 {@code schemas=PUBLIC} 收敛范围（与 H2 元数据大写口径对齐；
 * 不传 schemas 时默认全 catalog 会扫进 INFORMATION_SCHEMA 系统表，
 * 那是配置口径不是解析缺陷）。
 * 另注：H2 业务表 TABLE_TYPE 为 {@code BASE TABLE}（非 {@code TABLE}），
 * 解析器须一并放行（D19），否则业务表会被全过滤只剩系统表。
 * 断言落在业务结论上：注册表、swagger/openapi 同类、未知回 null、
 * 业务表与列被真实读出、产品名与标题、连接型选项的类型校验。</p>
 */
class DocumentParserTest {

    private static DocumentData parsePublicSchema(String dbName) throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE app_note (id BIGINT PRIMARY KEY, title VARCHAR(64))");
            statement.execute("COMMENT ON TABLE app_note IS 'notes table'");
        }
        DocumentParser parser = DocumentParser.create("database");
        assertNotNull(parser);
        return parser.parse(DocumentConfig.builder()
                .type("database")
                .url("jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1")
                .username("sa")
                .password("")
                .options(Map.of("schemas", "PUBLIC"))
                .build());
    }

    @Test
    void databaseSwaggerOpenapiAreRegistered() {
        Set<String> names = ServiceProvider.of(DocumentParser.class).getExtensions();
        assertTrue(names.contains("DATABASE"), "注册表必须含 DATABASE，实际 " + names);
        assertTrue(names.contains("SWAGGER"), "注册表必须含 SWAGGER，实际 " + names);
        assertTrue(names.contains("OPENAPI"), "注册表必须含 OPENAPI，实际 " + names);
        DocumentParser database = DocumentParser.create("database");
        DocumentParser swagger = DocumentParser.create("swagger");
        DocumentParser openapi = DocumentParser.create("openapi");
        assertNotNull(database);
        assertNotNull(swagger);
        assertNotNull(openapi);
        assertEquals(DatabaseDocumentParser.class, database.getClass());
        assertEquals(swagger.getClass(), openapi.getClass(),
                "swagger/openapi 必须是同一实现的双别名");
        assertNull(DocumentParser.create("no-such-parser"), "未知类型必须返回 null");
    }

    @Test
    void databaseParsesBusinessTableFromH2() throws Exception {
        DocumentData data = parsePublicSchema("doc-parser-test");
        assertEquals("H2", data.getProductName());
        assertEquals(List.of("APP_NOTE"),
                data.getTables().stream().map(TableData::getTableName).sorted().toList(),
                "指定 PUBLIC schema 时只能解析到业务表，不得混入 INFORMATION_SCHEMA 系统表");
        TableData table = data.getTables().get(0);
        assertEquals("PUBLIC", table.getSchema(),
                "业务表 schema 必须是元数据直读的 PUBLIC（H2 口径）");
        assertEquals("notes table", table.getRemark(), "表备注必须真实读出（COMMENT 语句）");
        assertEquals(2, table.getColumns().size(), "app_note 的两列必须被真实读出，实际 " + table.getColumns());
        assertTrue(table.getColumns().stream().anyMatch(c -> "ID".equals(c.getColumnName()) && c.isPrimaryKey()),
                "id 列必须标为主键（getPrimaryKeys 回填），实际 " + table.getColumns());
        assertTrue(table.getColumns().stream().anyMatch(c -> "TITLE".equals(c.getColumnName())),
                "title 列必须被读出，实际 " + table.getColumns());
        assertTrue(data.getTitle() != null && data.getTitle().contains("数据库设计文档"),
                "标题必须由解析器生成，实际 " + data.getTitle());
    }

    @Test
    void connectionOptionTypeIsValidated() {
        DocumentParser parser = DocumentParser.create("database");
        assertNotNull(parser);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                parser.parse(DocumentConfig.builder()
                        .options(Map.of("connection", "not-a-connection"))
                        .build()),
                "connection 选项不是 JDBC Connection 时必须显式拒绝");
    }
}
