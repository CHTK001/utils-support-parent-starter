package com.chua.redis.support.client;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.cluster.ClusterManager;
import com.chua.datasource.support.user.UserManager;
import com.chua.redis.support.cluster.RedisClusterManager;
import com.chua.redis.support.user.RedisUserManager;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Redis/Valkey 的用户（ACL）与集群两个门户测试。
 *
 * <p>本机没有 Redis 服务端，真实 ACL/CLUSTER 命令链路属未实测；本测试锁住的是
 * 「连接串解析、SPI 别名可达、参数违约与未知动作必须显式拒绝」——这些不依赖服务端。</p>
 */
class RedisOpsPortalTest {

    /**
     * 连接串解析：账号口令、库号、TLS 与缺失主机都必须按口径处理。
     */
    @Test
    void redisUriParsesUri() {
        RedisUri uri = RedisUri.of("redis://app:p%40ss@127.0.0.1:6380/3");
        assertEquals("127.0.0.1", uri.host());
        assertEquals(6380, uri.port());
        assertEquals("app", uri.username());
        assertEquals("p@ss", uri.password());
        assertEquals(3, uri.database());
        assertFalse(uri.tls());

        RedisUri defaultPort = RedisUri.of("redis://127.0.0.1");
        assertEquals(RedisUri.DEFAULT_PORT, defaultPort.port());
        assertEquals(0, defaultPort.database());
        assertTrue(defaultPort.username().isEmpty());

        assertTrue(RedisUri.of("rediss://127.0.0.1:6379").tls());
        assertThrows(IllegalArgumentException.class, () -> RedisUri.of(""), "空连接串必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> RedisUri.of("127.0.0.1:6379"), "缺协议前缀必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> RedisUri.of("mysql://127.0.0.1:3306"), "错协议必须拒绝");
        assertEquals("redis://127.0.0.1:6379/0", RedisUri.of("redis://127.0.0.1:6379").describe(),
                "错误文案/日志里不得出现口令");
    }

    /**
     * 用户管理：别名可达、type 正确、空用户名拒绝。
     */
    @Test
    void userManagerResolvesByAlias() {
        UserManager redis = ServiceProvider.of(UserManager.class)
                .getNewExtension("redis", "redis://127.0.0.1:6379");
        assertNotNull(redis, "redis 别名必须在 UserManager 索引里登记");
        assertEquals("redis", redis.type());
        assertThrows(IllegalArgumentException.class, () -> redis.createUser(""));
    }

    /**
     * 集群：别名可达、tasks 为空表、未知动作与非法 option 必须拒绝（且不建连）。
     */
    @Test
    void clusterManagerRejectsUnknownAction() {
        ClusterManager redis = ServiceProvider.of(ClusterManager.class)
                .getNewExtension("redis", "redis://127.0.0.1:6379");
        assertNotNull(redis, "redis 别名必须在 ClusterManager 索引里登记");
        assertEquals("redis", redis.type());
        assertTrue(redis.actions().containsKey(RedisClusterManager.ACTION_FAILOVER));
        assertTrue(redis.tasks().isEmpty(), "Redis 没有 DDL 任务队列，必须返回空表而不是报错");

        var rejected = redis.execute(new ClusterManager.Command("flush-cluster", Map.of()));
        assertFalse(rejected.success());
        assertTrue(rejected.message().contains("不支持"), rejected.message());

        var badOption = redis.execute(new ClusterManager.Command("failover", Map.of("option", "HARD")));
        assertFalse(badOption.success());
        assertTrue(badOption.message().contains("option"), badOption.message());
    }

    /**
     * 两个实现都要求连接串作为构造参数：无参 {@code getExtension} 必须拿不到实例（设计如此）。
     */
    @Test
    void managersRequireConnectionUri() {
        assertEquals(null, ServiceProvider.of(UserManager.class).getExtension("redis"),
                "连接串是必需参数，getExtension 应返回 null，调用方必须走 getNewExtension");
        assertNotNull(new RedisUserManager("redis://127.0.0.1:6379"));
        assertNotNull(new RedisClusterManager("redis://127.0.0.1:6379"));
    }
}
