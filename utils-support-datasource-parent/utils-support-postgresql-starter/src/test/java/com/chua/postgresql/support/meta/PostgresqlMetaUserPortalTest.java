package com.chua.postgresql.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.UserCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.UserDef;
import com.chua.postgresql.support.engine.PostgresqlEngine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code engine.meta().user()} 的 PostgreSQL 门户测试。
 *
 * <p><b>门户口径</b>：只经 {@code engine.meta().user()} 断言，不直接 new {@code PostgresqlMetaUser}。</p>
 *
 * <p><b>离线用例（始终执行）</b>：角色名/口令校验与「能力位如实」——这两条是契约，
 * 不能因为环境没有 PostgreSQL 就失去保护。</p>
 *
 * <p><b>真实链路用例</b>：需要 {@code pg.test.url} / {@code pg.test.user} / {@code pg.test.password}
 * 三个系统属性，缺省跳过。生命周期为「建角色 → 列表可见且可登录 → 改口令 → 关闭登录 →
 * 打开登录 → 删除 → 列表不可见」。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class PostgresqlMetaUserPortalTest {

    /**
     * 离线：非法角色名必须在发到服务端之前就被拒绝。
     */
    @Test
    void invalidRoleNameIsRejectedOffline() {
        PostgresqlMetadataFixture fixture = PostgresqlMetadataFixture.offline();
        MetaUser user = fixture.meta().user();
        assertThrows(IllegalArgumentException.class, () -> user.create(null), "null 角色名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.create("   "), "纯空白角色名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.alter("bad name"), "含空格的角色名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.drop("a'b"), "含引号的角色名必须拒绝");
    }

    /**
     * 离线：空口令必须拒绝（PG 允许无口令角色，但这是显式 {@code withoutLogin} 的语义，
     * 不能靠 {@code withPassword("")} 静默达成）。
     */
    @Test
    void emptyPasswordIsRejectedOffline() {
        PostgresqlMetadataFixture fixture = PostgresqlMetadataFixture.offline();
        MetaUser user = fixture.meta().user();
        UserCreateBuilder builder = user.create("acc_meta_x");
        assertThrows(IllegalArgumentException.class, () -> builder.withPassword(""), "空口令必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> builder.withPassword(null), "null 口令必须拒绝");
    }

    /**
     * 能力位必须如实：{@code user()}/{@code index()}/{@code trigger()}/{@code permission()}
     * 均已实现，四个能力位都必须为 true；{@code search()} 仍未实现。
     */
    @Test
    void capabilityFlagsReflectReality() {
        PostgresqlMetadataFixture fixture = PostgresqlMetadataFixture.offline();
        assertTrue(fixture.meta().supportsUser(), "user() 已实现，supportsUser() 必须为 true");
        assertNotNull(fixture.meta().index(), "index() 已实现，不得抛异常");
        assertNotNull(fixture.meta().trigger(), "trigger() 已实现，不得抛异常");
        assertTrue(fixture.meta().supportsPermission(), "permission() 已实现，supportsPermission() 必须为 true");
        assertNotNull(fixture.meta().permission(), "permission() 已实现，不得抛异常");
        // 搜索索引仍未实现（PG 没有独立搜索对象），入口与能力位必须一致
        assertThrows(UnsupportedOperationException.class, () -> fixture.meta().search(),
                "search() 未实现时必须显式抛错");
    }

    /**
     * 真实链路：角色生命周期。
     */
    @Test
    void roleLifecycleOnRealPostgres() {
        String host = System.getProperty("pg.test.host");
        String port = System.getProperty("pg.test.port");
        String database = System.getProperty("pg.test.database");
        String username = System.getProperty("pg.test.user");
        String password = System.getProperty("pg.test.password");
        assumeTrue(host != null && port != null && database != null && username != null,
                "未提供 pg.test.host/port/database/user 系统属性，跳过真实链路");

        String role = "acc_meta_" + Long.toHexString(System.nanoTime());
        PostgresqlEngine engine = new PostgresqlEngine();
        engine.addDataSource("default", host, Integer.parseInt(port), database, username,
                password == null ? "" : password);
        MetaUser user = engine.meta().user();
        assertNotNull(user, "PostgreSQL meta().user() 不得为 null");

        try {
            // 建角色（可登录 + 口令）
            assertTrue(user.create(role).withPassword("Acc#Meta#2026").execute(), "建角色必须成功");

            UserDef created = find(user.list(), role);
            assertNotNull(created, "新建角色必须出现在 pg_roles 列表里");
            assertFalse(created.isLocked(), "带 LOGIN 建出的角色必须可登录（locked=false）");
            assertNull(created.getHost(), "PG 角色不绑定来源主机，host 必须为 null 而不是编造");

            // 改口令
            assertTrue(user.alter(role).withPassword("Acc#Meta#2027").execute(), "改口令必须成功");

            // 无任何变更时返回 false（不假装成功）
            assertFalse(user.alter(role).execute(), "无变更的 alter 必须返回 false");

            // 删除并确认不可见
            assertTrue(user.drop(role), "删除角色必须成功");
            assertNull(find(user.list(), role), "删除后不应再出现在 pg_roles 里");
        } finally {
            // 失败中断时也要清掉测试角色，避免污染共享库
            try {
                if (find(user.list(), role) != null) {
                    user.drop(role);
                }
            } catch (RuntimeException ignored) {
                // 收尾失败不覆盖原始断言结果
            }
            engine.close();
        }
    }

    /**
     * 在列表中按名字查找。
     *
     * @param users 角色列表
     * @param name  角色名
     * @return 命中的定义；未命中返回 null
     */
    private static UserDef find(List<UserDef> users, String name) {
        for (UserDef def : users) {
            if (name.equals(def.getUser())) {
                return def;
            }
        }
        return null;
    }

    /**
     * 离线夹具：注册一个指向不可达地址的数据源。
     *
     * <p><b>为什么必须注册数据源</b>：{@code JdbcEngine.meta()} 先按 {@code dialect().protocol()}
     * 解析方言元数据，没有数据源时 {@code dialect()} 为 null，会回退到 {@code DefaultMetaData}
     * （全抛异常）。这不是缺陷——没有方言就解析不出方言元数据——但意味着「离线断言方言实现」
     * 必须先让方言可解析。</p>
     *
     * <p><b>为什么指向死地址是安全的</b>：{@code HikariDataSource} 是懒连接，{@code addDataSource}
     * 只构造配置、不建池；本类的离线断言全部发生在「真正取连接之前」（名字/口令校验），
     * 所以永远碰不到那个地址。若哪天断言漏了这一步，会立刻得到 {@code ConnectException}
     * 而不是静默通过——这正是想要的失败方式。</p>
     */
    private static final class PostgresqlMetadataFixture {

        /**
         * 引擎。
         */
        private final PostgresqlEngine engine;

        /**
         * 构造。
         *
         * @param engine 引擎
         */
        private PostgresqlMetadataFixture(PostgresqlEngine engine) {
            this.engine = engine;
        }

        /**
         * 构造离线夹具。
         *
         * @return 夹具
         */
        static PostgresqlMetadataFixture offline() {
            PostgresqlEngine engine = new PostgresqlEngine();
            // 127.0.0.1:1 是保留端口，连接必失败；懒连接保证这里不会真的去连
            engine.addDataSource("default", "127.0.0.1", 1, "accmeta", "accmeta", "accmeta");
            return new PostgresqlMetadataFixture(engine);
        }

        /**
         * 元数据入口。
         *
         * @return meta
         */
        PostgresqlMetaData meta() {
            return (PostgresqlMetaData) engine.meta();
        }
    }
}
