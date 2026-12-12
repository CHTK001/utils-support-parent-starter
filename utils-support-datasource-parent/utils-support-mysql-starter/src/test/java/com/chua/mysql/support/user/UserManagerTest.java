package com.chua.mysql.support.user;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.user.UserManager;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link UserManager} 门户测试：MySQL 注册与无数据源显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code mysql} 实现后 {@code listUsers}。
 * 真实账号读写需真实 MySQL（本机无服务器），本类只断言离线可证结论：
 * 注册表、类型标识、未知实现回 {@code null}、未注入 {@code DataSource}
 * 时查询显式失败。真实账号读写标未实测。</p>
 */
class UserManagerTest {

    @Test
    void mysqlUserManagerIsRegistered() {
        Set<String> names = ServiceProvider.of(UserManager.class).getExtensions();
        assertTrue(names.contains("MYSQL"), "注册表必须含 MYSQL，实际 " + names);
        UserManager manager = ServiceProvider.of(UserManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertEquals(MysqlUserManager.class, manager.getClass());
        assertEquals("mysql", manager.type());
    }

    @Test
    void unknownManagerReturnsNull() {
        assertNull(ServiceProvider.of(UserManager.class).getExtension("no-such-db"),
                "未知内核必须返回 null（契约口径）");
    }

    @Test
    void missingDataSourceFailsExplicitly() {
        UserManager manager = ServiceProvider.of(UserManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertThrows(RuntimeException.class, manager::listUsers,
                "未注入 DataSource 时必须显式失败，不得返回空列表冒充无用户");
    }
}
