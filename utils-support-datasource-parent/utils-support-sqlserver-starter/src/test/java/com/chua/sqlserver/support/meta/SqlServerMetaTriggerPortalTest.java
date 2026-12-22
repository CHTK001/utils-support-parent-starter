package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.lang.datasource.meta.MetaTrigger;
import com.chua.common.support.lang.datasource.meta.TriggerCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.TriggerDef;
import com.chua.sqlserver.support.engine.SqlServerEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code engine.meta().trigger()} 的 SQL Server 门户测试。
 *
 * <p>所有用例只通过引擎元数据门户获取 {@link MetaTrigger}，不直接实例化
 * {@code SqlServerMetaTrigger}。离线用例验证方言差异被显式拒绝（BEFORE、
 * FOR EACH ROW、注释子句、INSTEAD OF）与能力位；真实链路用例由系统属性门控，
 * 覆盖创建、读取、禁用、启用与删除的完整生命周期。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class SqlServerMetaTriggerPortalTest {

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
     * 离线：SQL Server 没有的写法必须在发出任何语句之前被拒绝。
     */
    @Test
    void unsupportedDialectOptionsAreRejectedOffline() {
        MetaTrigger trigger = offlineEngine().meta().trigger();

        TriggerCreateBuilder builder = trigger.create("acc_meta_trigger")
                .onTable("dbo.acc_meta_table");
        assertThrows(UnsupportedOperationException.class, () -> builder.before("INSERT"),
                "SQL Server DML 触发器没有 BEFORE，必须拒绝");
        assertThrows(UnsupportedOperationException.class, () -> builder.forEachRow(),
                "SQL Server 只有语句级触发，forEachRow 必须拒绝");
        assertThrows(UnsupportedOperationException.class, () -> builder.comment("说明"),
                "SQL Server 触发器没有注释子句，必须拒绝");
        assertThrows(UnsupportedOperationException.class, () -> builder.insteadOf("INSERT"),
                "INSTEAD OF 只用于视图，必须拒绝");
    }

    /**
     * 离线：事件名与必需字段在访问数据库之前完成校验。
     */
    @Test
    void invalidArgumentsAreRejectedOffline() {
        MetaTrigger trigger = offlineEngine().meta().trigger();

        assertThrows(IllegalArgumentException.class,
                () -> trigger.create("acc_meta_trigger").onTable("dbo.t").after("MERGE"),
                "SQL Server 触发事件只支持 INSERT/UPDATE/DELETE");
        assertThrows(IllegalArgumentException.class,
                () -> trigger.create("acc_meta_trigger").onTable("dbo.t").after(""),
                "空事件必须拒绝");
        assertThrows(IllegalStateException.class,
                () -> trigger.create("acc_meta_trigger").after("INSERT").body("SELECT 1").execute(),
                "未指定表名时 execute 必须拒绝");
        assertThrows(IllegalStateException.class,
                () -> trigger.create("acc_meta_trigger").onTable("dbo.t").body("SELECT 1").execute(),
                "未指定事件时 execute 必须拒绝");
        assertThrows(IllegalStateException.class,
                () -> trigger.create("acc_meta_trigger").onTable("dbo.t").after("INSERT").execute(),
                "触发器体为空时 execute 必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> trigger.create(null).onTable("dbo.t").after("INSERT").body("SELECT 1").execute(),
                "触发器名为空必须拒绝");
        assertThrows(IllegalStateException.class, () -> trigger.get(null),
                "无触发器名上下文时 get(null) 必须拒绝");
        assertThrows(IllegalStateException.class, () -> trigger.drop(null),
                "删除时未指定触发器名必须拒绝");
        assertThrows(IllegalStateException.class, () -> trigger.enable(null),
                "启用时未指定触发器名必须拒绝");
        assertThrows(IllegalStateException.class, () -> trigger.disable(null),
                "禁用时未指定触发器名必须拒绝");
    }

    /**
     * 离线：能力位必须与门户入口一致。
     */
    @Test
    void capabilityFlagMatchesPortalEntryOffline() {
        MetaData meta = offlineEngine().meta();

        assertTrue(meta.supportsTrigger(), "trigger() 已实现时 supportsTrigger() 必须为 true");
        assertDoesNotThrow(() -> assertNotNull(meta.trigger(), "trigger() 门户入口不得返回 null"),
                "声明支持触发器后 trigger() 不得仍抛异常");
        assertDoesNotThrow(() -> assertNotNull(meta.trigger("acc_meta_trigger"),
                "trigger(String) 门户入口不得返回 null"),
                "带名入口不得抛异常");
    }

    /**
     * 真实链路：建触发器、读取、禁用、启用、删除的完整生命周期。
     *
     * <p>必须提供 {@code sqlserver.test.host}、{@code sqlserver.test.port}、
     * {@code sqlserver.test.database}、{@code sqlserver.test.user} 和
     * {@code sqlserver.test.password} 五个系统属性，任一缺失时跳过。</p>
     */
    @Test
    void triggerLifecycleOnRealSqlServer() {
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

        String suffix = Long.toHexString(System.nanoTime());
        String tableName = "acc_meta_trg_t_" + suffix;
        String auditTable = "acc_meta_trg_a_" + suffix;
        String triggerName = "acc_meta_trg_" + suffix;

        SqlServerEngine engine = new SqlServerEngine();
        engines.add(engine);
        engine.addDataSource("default", host, port, database, adminUser, adminPassword);
        MetaData meta = engine.meta();
        MetaTrigger trigger = meta.trigger();

        try {
            engine.executeSql("CREATE TABLE [dbo].[" + tableName + "] ([id] INT NOT NULL)");
            engine.executeSql("CREATE TABLE [dbo].[" + auditTable + "] ([note] NVARCHAR(64) NOT NULL)");

            TriggerDef created = trigger.create(triggerName)
                    .onTable("dbo." + tableName)
                    .after("insert")
                    .body("INSERT INTO [dbo].[" + auditTable + "] ([note]) VALUES ('fired')")
                    .execute();
            assertNotNull(created, "创建成功后必须回读触发器定义");
            assertEquals(triggerName, created.getName(), "回读的触发器名必须与创建时一致");
            assertEquals(tableName, created.getTableName(), "回读的所属表必须与创建时一致");
            assertEquals("AFTER", created.getTiming(), "SQL Server DML 触发器恒为 AFTER");
            assertEquals("INSERT", created.getEvent(), "事件名必须归一为大写 INSERT");
            assertFalse(created.isForEachRow(), "SQL Server 只有语句级触发，forEachRow 必须为 false");
            assertEquals("ENABLED", created.getStatus(), "缺省创建为启用态");
            assertEquals(database, created.getCatalog(), "catalog 必须是当前库名");

            TriggerDef loaded = trigger.get(triggerName);
            assertNotNull(loaded, "get(name) 必须能读到刚创建的触发器");
            assertEquals(triggerName, loaded.getName(), "get(name) 命中的触发器名必须一致");

            List<TriggerDef> onTable = trigger().onTable("dbo." + tableName).list();
            assertTrue(onTable.stream().anyMatch(def -> triggerName.equals(def.getName())),
                    "onTable 过滤后必须只返回该表下包含该触发器的定义");

            assertTrue(trigger.disable(triggerName), "DISABLE TRIGGER 必须成功");
            assertEquals("DISABLED", trigger.get(triggerName).getStatus(),
                    "禁用后 is_disabled 必须读回 DISABLED");
            assertTrue(trigger.enable(triggerName), "ENABLE TRIGGER 必须成功");
            assertEquals("ENABLED", trigger.get(triggerName).getStatus(),
                    "启用后状态必须回到 ENABLED");

            assertTrue(trigger.drop(triggerName), "DROP TRIGGER 必须成功");
            assertNull(trigger.get(triggerName), "删除后不得继续读到该触发器");
            assertFalse(trigger.drop(triggerName), "删除不存在的触发器必须返回 false");
        } finally {
            try {
                if (trigger.get(triggerName) != null) {
                    trigger.drop(triggerName);
                }
            } catch (RuntimeException ignored) {
                // 清理异常不能覆盖原始断言结果
            }
            dropTableQuietly(engine, tableName);
            dropTableQuietly(engine, auditTable);
        }
    }

    /**
     * 门户取触发器入口，便于在真实链路里继续链式调用。
     *
     * @return 触发器门户
     */
    private MetaTrigger trigger() {
        return engines.get(engines.size() - 1).meta().trigger();
    }

    /**
     * 清理表，失败只记录不抛。
     *
     * @param engine    引擎
     * @param tableName 表名
     */
    private static void dropTableQuietly(Engine engine, String tableName) {
        try {
            engine.executeSql("IF OBJECT_ID('dbo." + tableName + "', 'U') IS NOT NULL "
                    + "DROP TABLE [dbo].[" + tableName + "]");
        } catch (RuntimeException ignored) {
            // 清理异常不能覆盖原始断言结果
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
     * 判断字符串是否包含非空白内容。
     *
     * @param value 待判断字符串
     * @return 非 null 且包含非空白内容时返回 {@code true}
     */
    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
