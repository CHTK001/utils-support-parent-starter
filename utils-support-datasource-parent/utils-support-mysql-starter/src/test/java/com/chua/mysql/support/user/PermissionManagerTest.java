package com.chua.mysql.support.user;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.permission.PermissionManager;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PermissionManager} 门户测试：MySQL 注册与无数据源显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code mysql} 实现后 {@code listPermissions}。
 * 真实权限读写需真实 MySQL（本机无服务器），本类只断言离线可证结论：
 * 注册表、类型标识、未知实现回 {@code null}、未注入 {@code DataSource}
 * 时查询显式失败。真实权限读写标未实测。</p>
 */
class PermissionManagerTest {

    @Test
    void mysqlPermissionManagerIsRegistered() {
        Set<String> names = ServiceProvider.of(PermissionManager.class).getExtensions();
        assertTrue(names.contains("MYSQL"), "注册表必须含 MYSQL，实际 " + names);
        PermissionManager manager = ServiceProvider.of(PermissionManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertEquals(MysqlPermissionManager.class, manager.getClass());
        assertEquals("mysql", manager.type());
    }

    @Test
    void unknownManagerReturnsNull() {
        assertNull(ServiceProvider.of(PermissionManager.class).getExtension("no-such-db"),
                "未知内核必须返回 null（契约口径）");
    }

    @Test
    void missingDataSourceFailsExplicitly() {
        PermissionManager manager = ServiceProvider.of(PermissionManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertThrows(RuntimeException.class, manager::listPermissions,
                "未注入 DataSource 时必须显式失败，不得返回空列表冒充无权限记录");
    }
}
