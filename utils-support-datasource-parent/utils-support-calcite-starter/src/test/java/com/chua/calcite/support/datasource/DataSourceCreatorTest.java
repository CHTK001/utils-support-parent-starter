package com.chua.calcite.support.datasource;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.datasource.DataSourceCreator;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DataSourceCreator} 门户测试：Calcite 聚合数据源的真实跨源查询。
 *
 * <p>门户入口 = SPI 按名取 {@code calcite} 创建器（接口无 {@code create()}，
 * 类型化创建方法在实现类上，按 SPI 取实例后窄化是契约允许的唯一形态），
 * 再经标准 JDBC {@code Connection/Statement} 查询统一数据源。
 * 断言落在业务结论上：注册表含 CALCITE 且未知实现回落 {@code @SpiDefault}、
 * 虚拟 scheme+表可查且行数据与 COUNT 正确、{@code addTable} 自动归入
 * scheme、空创建器仍产出可用连接、三入口 null 守卫显式拒绝。</p>
 *
 * <p>探针口径：聚合查询需 calcite-core/avatica/linq4j 与 protobuf、janino 等
 * Calcite 运行时依赖在类路径（由本模块 pom 依赖提供）。</p>
 */
class DataSourceCreatorTest {

    private static CalciteDataSourceCreator creator() {
        DataSourceCreator found = ServiceProvider.of(DataSourceCreator.class).getExtension("calcite");
        assertNotNull(found, "calcite 名必须能 SPI 取到实现");
        assertEquals(CalciteDataSourceCreator.class, found.getClass());
        return (CalciteDataSourceCreator) found;
    }

    @Test
    void unknownCreatorNameFallsBackToWorkingCalciteCreator() throws Exception {
        DataSourceCreator unknown = ServiceProvider.of(DataSourceCreator.class).getExtension("no-such-creator");
        assertNotNull(unknown, "@SpiDefault：未知名必须回落默认 calcite 创建器");
        CalciteDataSourceCreator creator = (CalciteDataSourceCreator) unknown;
        creator.addTable("fallback", new CalciteDataTable("items",
                List.of("code"), List.of(String.class)).addRow("ok"));
        try (Connection conn = creator.create().getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT code FROM fallback.items")) {
            assertTrue(rs.next(), "默认创建器必须能查出虚拟表行");
            assertEquals("ok", rs.getString(1));
            assertFalse(rs.next());
        }
    }

    @Test
    void virtualSchemeTableIsQueryable() throws Exception {
        CalciteDataSourceCreator creator = creator();
        creator.addScheme(new CalciteDataScheme("sales")
                .addTable(new CalciteDataTable("orders",
                        List.of("id", "name"),
                        List.of(Integer.class, String.class))
                        .addRow(1, "apple")
                        .addRow(2, "banana")));
        DataSource dataSource = creator.create();
        assertNotNull(dataSource);

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT id, name FROM sales.orders ORDER BY id");
            ResultSetMetaData md = rs.getMetaData();
            assertEquals(2, md.getColumnCount());
            assertEquals("id", md.getColumnLabel(1));
            assertEquals("name", md.getColumnLabel(2));
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getInt(1) + ":" + rs.getString(2));
            }
            assertEquals(List.of("1:apple", "2:banana"), rows, "虚拟表行必须按序读回");

            ResultSet count = st.executeQuery("SELECT COUNT(*) FROM sales.orders");
            count.next();
            assertEquals(2, count.getInt(1));
        }
    }

    @Test
    void addTableCreatesSchemeOnDemand() throws Exception {
        CalciteDataSourceCreator creator = creator();
        creator.addTable("shop", new CalciteDataTable("items",
                List.of("code"),
                List.of(String.class))
                .addRow("X1"));
        DataSource dataSource = creator.create();

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT code FROM shop.items");
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
            assertEquals(List.of("X1"), rows, "addTable 自动建的 scheme 必须可查");
        }
    }

    @Test
    void emptyCreatorStillProducesUsableDataSource() throws Exception {
        DataSource dataSource = creator().create();
        assertNotNull(dataSource);
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT 1")) {
            assertTrue(rs.next(), "空创建器产出的连接必须可执行真实查询");
            assertEquals(1, rs.getInt(1), "SELECT 1 结果应为 1");
            assertFalse(rs.next(), "SELECT 1 只应返回一行");
        }
    }

    @Test
    void nullArgumentsAreRejected() {
        CalciteDataSourceCreator creator = creator();
        assertThrows(NullPointerException.class, () -> creator.addDataSource(null, null),
                "addDataSource 空名/空源必须拒绝");
        assertThrows(NullPointerException.class, () -> creator.addScheme(null),
                "addScheme 空方案必须拒绝");
        assertThrows(NullPointerException.class, () -> creator.addTable(null, null),
                "addTable 空方案名必须拒绝");
    }
}
