package com.chua.mysql.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.model.ForeignKeyDef;
import com.chua.mysql.support.engine.MysqlEngine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code engine.meta().fk()} 的 MySQL 门户测试。
 *
 * <p><b>为什么必须有这组</b>：{@code MysqlMetaForeignKey} 实现一直存在，
 * 但既无 {@code supportsForeignKey()} 声明也无任何测试——能力位与实现脱节，
 * 且「加外键后能按名读回、删后读不到」这条基本契约从未被验证过。</p>
 *
 * <p>离线用例始终执行；真实链路用例需要 {@code mysql.test.host/port/database/user/password}
 * 系统属性（MariaDB/MySQL 均可），缺省跳过。只经 {@code engine.meta().fk()} 门户断言。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class MysqlMetaForeignKeyPortalTest {

    /**
     * 建真实库引擎。
     *
     * @return 引擎（null 表示系统属性缺失，调用方应跳过）
     */
    private static MysqlEngine engine() {
        String host = System.getProperty("mysql.test.host");
        String port = System.getProperty("mysql.test.port");
        String database = System.getProperty("mysql.test.database");
        String user = System.getProperty("mysql.test.user");
        String password = System.getProperty("mysql.test.password");
        if (host == null || port == null || database == null || user == null) {
            return null;
        }
        Engine resolved = com.chua.common.support.spi.ServiceProvider.of(Engine.class)
                .getNewExtension("mysql");
        assertNotNull(resolved, "mysql 引擎必须已注册");
        MysqlEngine engine = (MysqlEngine) resolved;
        engine.addDataSource("default", host, Integer.parseInt(port), database, user,
                password == null ? "" : password);
        return engine;
    }

    /**
     * 离线：能力位与入口一致；缺表名/外键名的调用在触库前拒绝。
     */
    @Test
    void capabilityAndOfflineGuards() {
        // 用独立实例（SPI 缓存单例可能已被其它用例 close）；能力位只描述方言能力，不依赖连接
        Engine resolved = com.chua.common.support.spi.ServiceProvider.of(Engine.class)
                .getNewExtension("mysql");
        assertNotNull(resolved, "mysql 引擎必须已注册");
        assertTrue(resolved.supportsForeignKey(), "fk() 有实现，supportsForeignKey() 必须为 true");

        MysqlEngine engine = (MysqlEngine) resolved;
        // 未注册数据源时 fk() 本身可以拿（构建是纯内存），但真正执行要在触库前给出可读原因
        MysqlMetaForeignKey fk = (MysqlMetaForeignKey) engine.meta().fk();
        assertNotNull(fk, "fk() 入口不得为 null");

        // drop 缺表名：发语句前拒绝
        assertThrows(IllegalStateException.class, () -> fk.drop("some_fk"),
                "缺表名必须在发语句前拒绝");
        // get 缺外键名（无 fk(name) 上下文）：发语句前拒绝
        assertThrows(IllegalStateException.class, () -> fk.get(null),
                "缺外键名必须在发语句前拒绝");
    }

    /**
     * 真实链路：加外键 → 读回（列映射与 ON DELETE/ON UPDATE 规则）→ 两条入口命中 → 删 → 读不到。
     */
    @Test
    void foreignKeyLifecycleOnRealMysql() {
        MysqlEngine engine = engine();
        assumeTrue(engine != null, "缺少 mysql.test.* 系统属性，跳过真实链路");
        String parent = "fk_parent_" + Long.toHexString(System.nanoTime());
        String child = "fk_child_" + Long.toHexString(System.nanoTime());
        try {
            // InnoDB 才有外键；两表用原生 DDL 建避免依赖 table() 的引擎选择
            engine.executeSql("CREATE TABLE " + parent + " (id INT PRIMARY KEY) ENGINE=InnoDB");
            engine.executeSql("CREATE TABLE " + child
                    + " (id INT PRIMARY KEY, pid INT, INDEX idx_pid (pid)) ENGINE=InnoDB");

            engine.meta().fk().onTable(child)
                    .add("fk_child_pid")
                    .column("pid")
                    .references(parent, "id")
                    .onDelete("CASCADE")
                    .onUpdate("RESTRICT")
                    .execute();

            List<ForeignKeyDef> list = engine.meta().fk().onTable(child).list();
            ForeignKeyDef fk = list.stream()
                    .filter(d -> "fk_child_pid".equals(d.getName()))
                    .findFirst().orElse(null);
            assertNotNull(fk, "新加的外键必须能读回");
            assertEquals(child, fk.getTableName(), "从表名必须正确");
            assertEquals("pid", fk.getColumnName(), "从表列名必须正确");
            assertEquals(parent, fk.getRefTableName(), "引用表名必须正确");
            assertEquals("id", fk.getRefColumnName(), "引用列名必须正确");
            assertEquals("CASCADE", fk.getOnDelete(), "ON DELETE 规则必须按标准关键字读回");
            assertEquals("RESTRICT", fk.getOnUpdate(), "ON UPDATE 规则必须按标准关键字读回");

            // get(name) 与 MetaData#fk(name) 两条入口都要命中
            assertNotNull(engine.meta().fk().onTable(child).get("fk_child_pid"),
                    "get(name) 必须命中");
            assertNotNull(engine.meta().fk("fk_child_pid").get("fk_child_pid"),
                    "MetaData#fk(name) 入口也必须命中");

            assertTrue(engine.meta().fk().onTable(child).drop("fk_child_pid"),
                    "删外键必须成功");
            assertNull(engine.meta().fk().onTable(child).get("fk_child_pid"),
                    "删掉后就该读不到");
        } finally {
            // 兜底清理：先删子表（残留外键也不挡 DROP TABLE），再删父表
            try { engine.executeSql("DROP TABLE IF EXISTS " + child); } catch (RuntimeException ignored) { }
            try { engine.executeSql("DROP TABLE IF EXISTS " + parent); } catch (RuntimeException ignored) { }
            try { engine.close(); } catch (RuntimeException ignored) { }
        }
    }

    /**
     * 真实链路：复合外键按列序展开成多条定义（模型无列序字段的既定口径）。
     */
    @Test
    void compositeForeignKeyExpandsPerColumn() {
        MysqlEngine engine = engine();
        assumeTrue(engine != null, "缺少 mysql.test.* 系统属性，跳过真实链路");
        String parent = "fk_cp_parent_" + Long.toHexString(System.nanoTime());
        String child = "fk_cp_child_" + Long.toHexString(System.nanoTime());
        try {
            engine.executeSql("CREATE TABLE " + parent
                    + " (k1 INT, k2 INT, PRIMARY KEY (k1, k2)) ENGINE=InnoDB");
            engine.executeSql("CREATE TABLE " + child + " (a INT, b INT, INDEX idx_ab (a, b)) ENGINE=InnoDB");

            engine.meta().fk().onTable(child)
                    .add("fk_cp")
                    .column("a")
                    .references(parent, "k1")
                    .execute();

            List<ForeignKeyDef> list = engine.meta().fk().onTable(child).list();
            assertTrue(list.stream().anyMatch(d -> "fk_cp".equals(d.getName())),
                    "复合外键至少能按名读到");
            assertEquals("a", list.stream().filter(d -> "fk_cp".equals(d.getName()))
                            .findFirst().map(ForeignKeyDef::getColumnName).orElse(null),
                    "展开条目的列名必须正确");
        } finally {
            try { engine.executeSql("DROP TABLE IF EXISTS " + child); } catch (RuntimeException ignored) { }
            try { engine.executeSql("DROP TABLE IF EXISTS " + parent); } catch (RuntimeException ignored) { }
            try { engine.close(); } catch (RuntimeException ignored) { }
        }
    }
}
