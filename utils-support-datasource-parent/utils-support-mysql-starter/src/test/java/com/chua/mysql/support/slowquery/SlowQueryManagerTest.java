package com.chua.mysql.support.slowquery;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.slowquery.SlowQueryManager;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SlowQueryManager} 门户测试：MySQL 注册与无数据源显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code mysql} 实现后 {@code listSlowQueries}。
 * 真实慢查询数据需 MySQL {@code performance_schema}（本机无服务器），
 * 本类只断言离线可证结论：注册表、类型标识、未知实现回 {@code null}、
 * 未注入 {@code DataSource}（框架 {@code DataSourceAware} 注入点）时查询
 * 显式失败而不是返回空列表冒充「无慢查询」。真实慢查询读取标未实测。</p>
 */
class SlowQueryManagerTest {

    @Test
    void mysqlManagerIsRegistered() {
        Set<String> names = ServiceProvider.of(SlowQueryManager.class).getExtensions();
        assertTrue(names.contains("MYSQL"), "注册表必须含 MYSQL，实际 " + names);
        SlowQueryManager manager = ServiceProvider.of(SlowQueryManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertEquals(MysqlSlowQueryManager.class, manager.getClass());
        assertEquals("mysql", manager.type());
    }

    @Test
    void unknownManagerReturnsNull() {
        assertNull(ServiceProvider.of(SlowQueryManager.class).getExtension("no-such-db"),
                "未知内核必须返回 null（契约口径：取不到实现即无慢查询能力）");
    }

    @Test
    void missingDataSourceFailsExplicitly() {
        SlowQueryManager manager = ServiceProvider.of(SlowQueryManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertThrows(RuntimeException.class, () -> manager.listSlowQueries(100, 5),
                "未注入 DataSource 时必须显式失败，不得返回空列表冒充无慢查询");
    }
}
