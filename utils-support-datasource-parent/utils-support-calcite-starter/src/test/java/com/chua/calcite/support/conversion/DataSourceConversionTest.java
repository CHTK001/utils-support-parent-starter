package com.chua.calcite.support.conversion;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.engine.DataSourceConversion;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DataSourceConversion} 门户测试：Calcite 数据源聚合真实查询。
 *
 * <p>门户入口 = SPI 按名取 {@code CALCITE} 转换器后
 * {@code convert(List, env)} / {@code convertNamed(Map)}，聚合结果是标准
 * {@link DataSource}，经 JDBC 查询验证。成员数据源用 H2 内存库真建表真插数
 * （每用例独立库名）。断言：注册表、顺序命名 ds_0 可查、命名模式按给定
 * schema 名可查、空集合两入口均显式拒绝。</p>
 */
class DataSourceConversionTest {

    private static DataSource memberH2() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:convtest-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t1 (id INT PRIMARY KEY, v VARCHAR(32))");
            st.execute("INSERT INTO t1 VALUES (1, 'one'), (2, 'two')");
        }
        return ds;
    }

    private static DataSourceConversion conversion() {
        DataSourceConversion conversion = ServiceProvider.of(DataSourceConversion.class).getExtension("CALCITE");
        assertNotNull(conversion, "CALCITE 名必须能 SPI 取到实现");
        assertEquals(CalciteDataSourceConversion.class, conversion.getClass());
        return conversion;
    }

    @Test
    void calciteConversionIsRegistered() {
        Set<String> names = ServiceProvider.of(DataSourceConversion.class).getExtensions();
        assertTrue(names.contains("CALCITE"), "注册表必须含 CALCITE，实际 " + names);
        assertEquals("CALCITE", conversion().type());
    }

    @Test
    void orderedConvertExposesDsZeroSchema() throws Exception {
        DataSourceConversion conversion = conversion();
        DataSource unified = conversion.convert(List.of(memberH2()), null);
        assertNotNull(unified);
        try (Connection c = unified.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ds_0.T1");
            rs.next();
            assertEquals(2, rs.getInt(1), "顺序命名 ds_0 下必须查到成员表 2 行");
        }
    }

    @Test
    void namedConvertExposesGivenSchema() throws Exception {
        DataSourceConversion conversion = conversion();
        Map<String, DataSource> named = new LinkedHashMap<>(Map.of("shop", memberH2()));
        DataSource unified = conversion.convertNamed(named);
        assertNotNull(unified);
        try (Connection c = unified.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT v FROM shop.T1 ORDER BY id");
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
            assertEquals(List.of("one", "two"), rows, "命名 schema 下必须读回真实行");
        }
    }

    @Test
    void emptyMembersAreRejected() {
        DataSourceConversion conversion = conversion();
        assertThrows(IllegalArgumentException.class, () -> conversion.convert(List.of(), null),
                "空成员列表必须显式拒绝");
        assertThrows(IllegalArgumentException.class, () -> conversion.convertNamed(Map.of()),
                "空命名映射必须显式拒绝");
    }
}
