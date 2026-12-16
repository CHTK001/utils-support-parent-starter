package com.chua.datasource.support.csv;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CSV 直灌门户测试：只经 {@link JdbcCsvLoader} 的 SPI 入口断言，不碰内部实现细节。
 *
 * <p>覆盖登记（两个方言可枚举）、按名取用、方言识别（含跨方言拒绝）与未注册方言返回 null。
 * 真实 LOAD/COPY 落库需要可用的 MySQL/PostgreSQL，不在单测内伪造连接。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
class JdbcCsvLoaderTest {

    private final ServiceProvider<JdbcCsvLoader> provider = ServiceProvider.of(JdbcCsvLoader.class);

    @Test
    void extensionsShouldListBothDialects() {
        List<String> names = provider.getExtensions().stream()
                .map(name -> name.toUpperCase(Locale.ROOT))
                .toList();
        for (String expected : List.of("MYSQL", "MARIADB", "POSTGRESQL", "H2", "DUCKDB")) {
            assertTrue(names.contains(expected), "扩展名应含 " + expected + "，实际: " + names);
        }
    }

    @Test
    void csvCellShouldFollowDialectEscaping() {
        JdbcCsvLoader mysql = provider.getExtension("mysql");
        JdbcCsvLoader postgresql = provider.getExtension("postgresql");
        assertEquals("\\N", mysql.csvCell(null), "MySQL 的 NULL 是字面 \\N");
        assertEquals("\\\\N", mysql.csvCell("\\N"), "MySQL 的反斜杠必须二次转义，否则会被当成 NULL");
        assertEquals("a\\nb", mysql.csvCell("a\nb"), "换行要转义成字面 \\n，否则 LOAD 会把一行拆成两行");
        assertEquals("\"\"", mysql.csvCell(""), "空串要写成引号包裹，避免与 NULL 混淆");
        assertEquals("", postgresql.csvCell(null), "标准 CSV 的 NULL 是不加引号的空字段");
        assertEquals("\"\"", postgresql.csvCell(""), "标准 CSV 的空串要加引号");
        assertEquals("\"a,b\"", postgresql.csvCell("a,b"));
        assertEquals("\"a\"\"b\"", postgresql.csvCell("a\"b"));
    }

    @Test
    void namedLookupShouldReturnDialectImplementation() {
        JdbcCsvLoader mysql = provider.getExtension("mysql");
        JdbcCsvLoader postgresql = provider.getExtension("postgresql");
        assertNotNull(mysql, "mysql 方言应可按名取到实现");
        assertNotNull(postgresql, "postgresql 方言应可按名取到实现");
        assertEquals("mysql", mysql.name());
        assertEquals("postgresql", postgresql.name());
    }

    @Test
    void supportsShouldFollowJdbcUrlScheme() {
        JdbcCsvLoader mysql = provider.getExtension("mysql");
        JdbcCsvLoader postgresql = provider.getExtension("postgresql");
        assertTrue(mysql.supports("jdbc:mysql://127.0.0.1:3306/acc"));
        assertTrue(mysql.supports("JDBC:MYSQL://127.0.0.1:3306/acc"), "方言判定应大小写不敏感");
        assertFalse(mysql.supports("jdbc:postgresql://127.0.0.1:5432/acc"), "MySQL 实现不得抢 PG 目标");
        assertFalse(mysql.supports(null), "空 URL 应判不支持");
        assertTrue(postgresql.supports("jdbc:postgresql://127.0.0.1:5432/acc"));
        assertFalse(postgresql.supports("jdbc:mysql://127.0.0.1:3306/acc"), "PG 实现不得抢 MySQL 目标");
    }

    @Test
    void unknownDialectShouldResolveToNull() {
        assertNull(provider.getExtension("oracle"), "未注册方言应返回 null，由调用方如实报不支持");
    }
}
