package com.chua.h2.support.flyway;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.flyway.Flyway;
import com.chua.common.support.lang.datasource.flyway.MigrationInfo;
import com.chua.h2.support.engine.H2Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Flyway} 门户测试：基于真实 H2 内存库执行真实 SQL 脚本。
 *
 * <p>门户口径：调用方只经 {@link Engine#flyway()} 取实例，用
 * {@code location / migrate / info / execute} 驱动迁移，因此断言全部落在门户入口，
 * 不为 DefaultFlyway / FlywayScripts / FlywayHistory 等实现类建测试。</p>
 *
 * <p>行为断言是业务结论级的：</p>
 * <ul>
 *   <li>脚本按版本顺序执行、执行过的不再执行（幂等）；</li>
 *   <li>info() 反映真实执行状态，而不是仅文件枚举；</li>
 *   <li>execute(Path) 单脚本执行且记账（重复执行必须失败而不是静默跳过）；</li>
 *   <li>非法脚本名必须被拒绝，不能当成版本执行。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
class FlywayTest {

    /**
     * 全用例共享一个 H2 内存库引擎（Engine SPI 是单例，close 后无法再建数据源），
     * 各用例用独立 memory 库名隔离，互不影响。
     */
    private static final H2Engine ENGINE = (H2Engine) Engine.create("h2");

    static {
        assertNotNull(ENGINE, "h2 引擎必须已注册");
        ENGINE.addDataSource("default", "jdbc:h2:mem:flyway_test_shared;DB_CLOSE_DELAY=-1;MODE=MySQL");
    }

    /**
     * 版本顺序与幂等：两次 migrate 只应用一次，第二次返回 0；info 反映已应用状态。
     *
     * @throws Exception IO 异常
     */
    @Test
    void migrateAppliesScriptsInOrderAndIsIdempotent(@TempDir Path dir) throws Exception {
        writeScript(dir, "V1__create_user.sql",
                "create table t_fly_user (id bigint primary key, name varchar(64));");
        writeScript(dir, "V2__add_age.sql", "alter table t_fly_user add column age int;");

        Flyway flyway = ENGINE.flyway().location(dir.toString());

        assertEquals(2, flyway.migrate(), "首次迁移应执行两个脚本");
        assertEquals(0, flyway.migrate(), "重复迁移不得再执行任何脚本");

        List<MigrationInfo> info = flyway.info();
        assertEquals(2, info.size());
        assertTrue(info.get(0).applied(), "V1 应标记已应用");
        assertTrue(info.get(1).applied(), "V2 应标记已应用");
        assertEquals(1, info.get(0).version());
        assertEquals(2, info.get(1).version());
        assertEquals("create_user", info.get(0).description());
        assertEquals("add_age", info.get(1).description());

        // 业务结论：迁移后的表真实生效
        List<Map<String, Object>> tables = ENGINE.query(
                "select count(*) c from information_schema.tables where table_name = 'T_FLY_USER'");
        assertEquals(1, ((Number) tables.get(0).get("C")).intValue(), "迁移后的表必须真实存在");
        ENGINE.execute("insert into t_fly_user (id, name, age) values (1, 'u', 18)");
        assertEquals(1, ((Number) ENGINE.query("select count(*) c from t_fly_user")
                .get(0).get("C")).intValue());
    }

    /**
     * 增量迁移：先迁 V1，再添加 V2 后 migrate 只执行新增脚本。
     *
     * @throws Exception IO 异常
     */
    @Test
    void migratePicksUpOnlyNewScripts(@TempDir Path dir) throws Exception {
        writeScript(dir, "V1__base.sql", "create table t_fly_base (id int primary key);");

        Flyway flyway = ENGINE.flyway().location(dir.toString());
        assertEquals(1, flyway.migrate());

        writeScript(dir, "V2__extend.sql", "create table t_fly_ext (id int primary key);");
        assertEquals(1, flyway.migrate(), "只应执行新增的 V2");
        assertEquals(0, flyway.migrate());

        List<MigrationInfo> info = flyway.info();
        assertEquals(2, info.size());
        assertTrue(info.stream().allMatch(MigrationInfo::applied));
    }

    /**
     * 单脚本执行：execute(Path) 返回 1 并记账；同一脚本再 execute 必须失败（表已存在），
     * 不得静默跳过或重复成功。
     *
     * @throws Exception IO 异常
     */
    @Test
    void executeRunsSingleScriptAndRecordsIt(@TempDir Path dir) throws Exception {
        Path script = writeScript(dir, "V9__single.sql",
                "create table t_fly_single (id int primary key);");

        Flyway flyway = ENGINE.flyway().location(dir.toString());
        assertEquals(1, flyway.execute(script), "单脚本执行应返回 1");

        IllegalStateException repeat = assertThrows(IllegalStateException.class,
                () -> flyway.execute(script), "同一脚本重复执行必须失败（表已存在）");
        assertTrue(repeat.getMessage().contains("V9__single.sql"),
                "失败信息必须指名脚本: " + repeat.getMessage());
    }

    /**
     * 非法脚本名必须被拒绝：不满足 {@code V{N}__{desc}.sql} 约定的文件不得当作迁移执行。
     *
     * @throws Exception IO 异常
     */
    @Test
    void rejectsInvalidScriptNames(@TempDir Path dir) throws Exception {
        writeScript(dir, "V1__ok.sql", "create table t_fly_ok (id int);");
        writeScript(dir, "not-a-migration.sql", "create table t_bad (id int);");

        Flyway flyway = ENGINE.flyway().location(dir.toString());
        assertEquals(1, flyway.migrate(), "只有合法命名的脚本被执行");
        List<Map<String, Object>> bad = ENGINE.query(
                "select count(*) c from information_schema.tables where table_name = 'T_BAD'");
        assertEquals(0, ((Number) bad.get(0).get("C")).intValue(), "非法脚本不得执行");
    }

    /**
     * 空目录与默认实现链：migrate 返回 0；migrateInit/migrateInitData 回落 migrate；
     * protocol()/separator()/continueOnError 三个默认方法返回 this 且不改行为。
     *
     * @throws Exception IO 异常
     */
    @Test
    void emptyDirectoryAndDefaultChainingAreNoOps(@TempDir Path dir) throws Exception {
        Flyway flyway = ENGINE.flyway().location(dir.toString());

        assertEquals(0, flyway.migrate(), "空目录不得执行任何脚本");

        Flyway chained = flyway.separator("__").protocol("h2").continueOnError(false);
        assertEquals(flyway, chained, "链式默认方法应返回自身");
        assertEquals(0, flyway.migrateInit(), "默认 migrateInit 回落 migrate");
        assertEquals(0, flyway.migrateInitData(), "默认 migrateInitData 回落 migrate");
        assertTrue(flyway.getFailedStatements().isEmpty(), "默认无失败语句");
        assertTrue(flyway.getFailureReasons().isEmpty(), "默认无失败原因");
        assertTrue(flyway.info().isEmpty(), "空目录 info 应为空");
        assertFalse(flyway.info().stream().anyMatch(MigrationInfo::applied));
    }

    /**
     * 真实失败场景：执行必然失败的 SQL 时必须抛出可定位异常，而不是静默吞掉。
     *
     * @throws Exception IO 异常
     */
    @Test
    void failingScriptSurfacesExplicitError(@TempDir Path dir) throws Exception {
        writeScript(dir, "V1__bad.sql",
                "create table t_fly_bad_x (id int); create table t_fly_bad_x (id int);");

        Flyway flyway = ENGINE.flyway().location(dir.toString());
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                flyway::migrate, "失败脚本必须抛异常");
        assertTrue(failure.getMessage().contains("V1__bad.sql"),
                "异常必须指名脚本: " + failure.getMessage());
    }

    /**
     * 写一个迁移脚本文件。
     *
     * @param dir      目录
     * @param fileName 文件名
     * @param sql      内容
     * @return 脚本路径
     * @throws Exception IO 异常
     */
    private static Path writeScript(Path dir, String fileName, String sql) throws Exception {
        Path file = dir.resolve(fileName);
        Files.writeString(file, sql, StandardCharsets.UTF_8);
        return file;
    }
}
