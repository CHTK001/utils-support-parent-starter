package com.chua.redis.support.meta;

import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.model.UserDef;
import com.chua.redis.support.engine.RediSearchEngine;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code RedisMetaUser} 门户测试。
 *
 * <p><b>门户口径</b>：只经 {@code engine.meta().user()} 断言——调用方真正使用的入口。
 * 真实链路部分需要可用的 Redis 6+（{@code redis.cli.test.host} / {@code redis.cli.test.port}
 * 系统属性，缺省跳过），不 mock 服务端。</p>
 *
 * <p><b>离线部分（始终执行）</b>：参数校验与「无连接池时给出可读原因」——
 * 这两条是设计契约，不能因为环境没装 Redis 就失去保护。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class RedisMetaUserPortalTest {

    /**
     * 离线：用户名为空必须拒绝（不能把空名发到服务端）。
     */
    @Test
    void blankUsernameIsRejected() {
        RedisMetaUser user = new RedisMetaUser(() -> null, () -> "redis://offline");
        assertThrows(IllegalArgumentException.class, () -> user.create(""), "空用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.alter("  "), "空白用户名必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> user.drop(null), "null 用户名必须拒绝");
    }

    /**
     * 离线：没有连接池时必须给出可读原因，而不是 NPE 或静默连默认地址。
     */
    @Test
    void missingPoolFailsWithReadableReason() {
        MetaUser user = new RedisMetaUser(() -> null, () -> "redis://offline");
        IllegalStateException error = assertThrows(IllegalStateException.class, user::list);
        assertTrue(error.getMessage() != null && error.getMessage().contains("连接池"),
                "异常必须点明缺连接池，实际: " + error.getMessage());
    }

    /**
     * 真实链路：建用户 → 列表可见 → 改口令 → 删除 → 列表不可见。
     *
     * <p>需要 Redis 6+ 且当前连接账号有 {@code ACL} 权限；
     * 用 {@code redis.cli.test.host} / {@code redis.cli.test.port} 指定，缺省跳过。</p>
     */
    @Test
    void aclUserLifecycleOnRealRedis() {
        String host = System.getProperty("redis.cli.test.host");
        String port = System.getProperty("redis.cli.test.port");
        assumeTrue(host != null && port != null, "未提供 redis.cli.test.host/port，跳过真实链路");

        String username = "acc_meta_" + Long.toHexString(System.nanoTime());
        JedisPoolConfig config = new JedisPoolConfig();
        config.setMaxTotal(2);
        JedisPool pool = new JedisPool(config, host, Integer.parseInt(port));
        try {
            RediSearchEngine engine = new RediSearchEngine();
            engine.addDataSource("default", new EngineDataSource<JedisPool>() {
                @Override
                public String name() {
                    return "default";
                }

                @Override
                public JedisPool getSource() {
                    return pool;
                }

                @Override
                public EngineDataSource<JedisPool> setSource(Object source) {
                    throw new UnsupportedOperationException("测试数据源不支持运行期替换");
                }

                @Override
                public com.chua.common.support.lang.datasource.dialect.Dialect getDialect() {
                    return null;
                }

                @Override
                public EngineDataSource<JedisPool> setDialect(
                        com.chua.common.support.lang.datasource.dialect.Dialect dialect) {
                    return this;
                }

                @Override
                public String url() {
                    return null;
                }

                @Override
                public String username() {
                    return null;
                }

                @Override
                public String password() {
                    return null;
                }

                @Override
                public void close() {
                    // 由外层 finally 统一关闭
                }
            });
            MetaUser user = engine.meta().user();
            assertNotNull(user, "Redis meta().user() 不得为 null");

            // 建用户（带口令）
            assertTrue(user.create(username).withPassword("Probe#2026!").execute(), "建用户必须成功");

            List<UserDef> afterCreate = user.list();
            assertTrue(afterCreate.stream().anyMatch(u -> username.equals(u.getUser())),
                    "新建用户必须出现在 ACL USERS 列表里");

            // 改口令（追加语义）
            assertTrue(user.alter(username).withPassword("Probe#2027!").execute(), "改口令必须成功");

            // 删除并确认不可见
            assertTrue(user.drop(username), "删除必须返回 true");
            assertFalse(user.list().stream().anyMatch(u -> username.equals(u.getUser())),
                    "删除后不应再出现在列表里");
            assertFalse(user.drop(username), "重复删除必须返回 false（幂等，不抛异常）");
        } finally {
            pool.close();
        }
    }
}
