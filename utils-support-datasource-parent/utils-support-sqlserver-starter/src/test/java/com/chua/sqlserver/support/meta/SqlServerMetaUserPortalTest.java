package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.UserAlterBuilder;
import com.chua.common.support.lang.datasource.meta.UserCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.UserDef;
import com.chua.sqlserver.support.engine.SqlServerEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code engine.meta().user()} 的 SQL Server 门户测试。
 *
 * <p>所有用例只通过引擎元数据门户获取 {@link MetaUser}，不直接实例化
 * {@code SqlServerMetaUser}。离线用例验证非法标识符、空口令和能力位；
 * 真实链路用例由系统属性门控，覆盖创建、查询、改口令和删除的完整生命周期。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class SqlServerMetaUserPortalTest {

    /**
     * 本测试类创建、需要在每个用例结束后关闭的引擎。
     */
    private final List<Engine> engines = new ArrayList<>();

    /**
     * 关闭测试期间创建的引擎和连接池。
     */
    @AfterEach
    void closeEngines() {
        for (Engine engine : engines) {
            try {
                engine.close();
            } catch (RuntimeException ignored) {
                // 清理失败不能覆盖真正的断言结果
            }
        }
        engines.clear();
    }

    /**
     * 离线：非法用户名必须在访问数据库之前被拒绝。
     */
    @Test
    void invalidUsernameIsRejectedOffline() {
        MetaUser user = offlineEngine().meta().user();

        assertThrows(IllegalArgumentException.class, () -> user.create(null),
                "null 用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.create("   "),
                "纯空白用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.create("bad name"),
                "含空白的用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.alter("a'b"),
                "含单引号的用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.drop("a];DROP LOGIN x;--"),
                "含语句分隔符的用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.create("dbo"),
                "dbo 是系统主体，不允许创建同名用户");
        assertThrows(IllegalArgumentException.class, () -> user.alter("PUBLIC"),
                "系统主体名必须按大小写不敏感方式拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.drop("sa"),
                "sa 是服务器管理登录名，不允许作为普通用户删除");
        assertThrows(IllegalArgumentException.class, () -> user.drop("a".repeat(129)),
                "超过 sysname 上限的用户名必须拒绝");
    }

    /**
     * 离线：创建和修改构建器必须拒绝空口令。
     */
    @Test
    void emptyPasswordIsRejectedOffline() {
        MetaUser user = offlineEngine().meta().user();
        UserCreateBuilder create = user.create("acc_meta_password");
        UserAlterBuilder alter = user.alter("acc_meta_password");

        assertThrows(IllegalArgumentException.class, () -> create.withPassword(null),
                "null 口令必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> create.withPassword(""),
                "空口令必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> alter.withPassword(null),
                "修改口令时 null 必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> alter.withPassword(""),
                "修改口令时空串必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> create.withPassword("p".repeat(129)),
                "超过 SQL Server 127/128 字符口径的口令必须拒绝");
    }

    /**
     * 离线：能力位必须与门户入口一致。
     */
    @Test
    void capabilityFlagMatchesPortalEntryOffline() {
        MetaData meta = offlineEngine().meta();

        assertTrue(meta.supportsUser(), "user() 已实现时 supportsUser() 必须为 true");
        assertDoesNotThrow(() -> assertNotNull(meta.user(), "user() 门户入口不得返回 null"),
                "声明支持用户管理后 user() 不得仍抛异常");
    }

    /**
     * 真实链路：创建登录名和数据库用户、列出、修改口令与删除。
     *
     * <p>必须提供 {@code sqlserver.test.host}、{@code sqlserver.test.port}、
     * {@code sqlserver.test.database}、{@code sqlserver.test.user} 和
     * {@code sqlserver.test.password} 五个系统属性，任一缺失时跳过。</p>
     */
    @Test
    void userLifecycleOnRealSqlServer() {
        String host = System.getProperty("sqlserver.test.host");
        String portText = System.getProperty("sqlserver.test.port");
        String database = System.getProperty("sqlserver.test.database");
        String adminUser = System.getProperty("sqlserver.test.user");
        String adminPassword = System.getProperty("sqlserver.test.password");

        assumeTrue(hasText(host) && hasText(portText) && hasText(database)
                        && hasText(adminUser) && adminPassword != null,
                "未提供 sqlserver.test.host/port/database/user/password 系统属性，跳过真实链路");

        final int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("sqlserver.test.port 不是合法整数: " + portText, e);
        }

        String username = "acc_meta_" + Long.toHexString(System.nanoTime());
        SqlServerEngine engine = new SqlServerEngine();
        engines.add(engine);
        engine.addDataSource("default", host, port, database, adminUser, adminPassword);
        MetaUser user = engine.meta().user();

        try {
            assertTrue(user.create(username).withPassword("Acc#Meta#2026!")
                    .execute(), "CREATE LOGIN 与 CREATE USER 两步必须成功");

            UserDef created = find(user.list(), username);
            assertNotNull(created, "新建数据库用户必须出现在 sys.database_principals 列表里");
            assertFalse(created.isLocked(), "新登录名默认启用，locked 必须映射为 false");
            assertNull(created.getHost(), "SQL Server 用户不绑定来源主机，host 必须为 null");

            assertTrue(user.alter(username).withPassword("Acc#Meta#2027!")
                    .execute(), "ALTER LOGIN 修改口令必须成功");
            assertFalse(user.alter(username).execute(),
                    "未设置任何变更的 alter 不得假装成功");

            assertTrue(user.drop(username), "DROP USER 与 DROP LOGIN 两步必须成功");
            assertNull(find(user.list(), username), "删除后数据库用户不得继续出现在列表中");
        } finally {
            try {
                if (find(user.list(), username) != null) {
                    user.drop(username);
                }
            } catch (RuntimeException ignored) {
                // 清理异常不能覆盖原始断言结果
            }
        }
    }

    /**
     * 创建指向不可达地址的离线 SQL Server 引擎。
     *
     * <p>Hikari 数据源是懒连接；离线用例只验证取连接前完成的参数校验和能力位，
     * 因此不会真的访问 {@code 127.0.0.1:1}。</p>
     *
     * @return 已登记待关闭的 SQL Server 引擎
     */
    private SqlServerEngine offlineEngine() {
        SqlServerEngine engine = new SqlServerEngine();
        engines.add(engine);
        engine.addDataSource("default", "127.0.0.1", 1, "accmeta", "accmeta", "accmeta");
        return engine;
    }

    /**
     * 在用户列表中按精确用户名查找。
     *
     * @param users 用户列表
     * @param name  用户名
     * @return 命中的用户定义；未命中时返回 {@code null}
     */
    private static UserDef find(List<UserDef> users, String name) {
        for (UserDef user : users) {
            if (name.equals(user.getUser())) {
                return user;
            }
        }
        return null;
    }

    /**
     * 判断字符串是否包含非空白内容。
     *
     * @param value 待判断字符串
     * @return 非 null 且包含非空白内容时返回 {@code true}
     */
    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
