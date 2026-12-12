package com.chua.mysql.support.process;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.process.ProcessManager;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProcessManager} 门户测试：MySQL 注册与无数据源显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code mysql} 实现后 {@code listProcesses} /
 * {@code killProcess}。真实会话读取需真实 MySQL（本机无服务器），本类只
 * 断言离线可证结论：注册表、类型标识、未知实现回 {@code null}、未注入
 * {@code DataSource} 时列举与结束都显式失败，不得谎报成功。
 * 真实会话读写标未实测。</p>
 */
class ProcessManagerTest {

    @Test
    void mysqlProcessManagerIsRegistered() {
        Set<String> names = ServiceProvider.of(ProcessManager.class).getExtensions();
        assertTrue(names.contains("MYSQL"), "注册表必须含 MYSQL，实际 " + names);
        ProcessManager manager = ServiceProvider.of(ProcessManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertEquals(MysqlProcessManager.class, manager.getClass());
        assertEquals("mysql", manager.type());
    }

    @Test
    void unknownManagerReturnsNull() {
        assertNull(ServiceProvider.of(ProcessManager.class).getExtension("no-such-db"),
                "未知内核必须返回 null（契约口径：取不到即无会话管理能力）");
    }

    @Test
    void missingDataSourceFailsExplicitly() {
        ProcessManager manager = ServiceProvider.of(ProcessManager.class).getExtension("mysql");
        assertNotNull(manager);
        assertThrows(RuntimeException.class, manager::listProcesses,
                "未注入 DataSource 时列举必须显式失败");
        assertThrows(RuntimeException.class, () -> manager.killProcess("99999"),
                "未注入 DataSource 时结束会话必须显式失败，不得谎报成功");
    }
}
