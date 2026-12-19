package com.chua.valkey.support.cluster;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.cluster.ClusterManager;
import com.chua.datasource.support.user.UserManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Valkey 两个运维门户的注册测试：确认 {@code valkey} 别名在 UserManager / ClusterManager 索引里，
 * 且复用 Redis 实现后 {@code type()} 报的是 valkey。
 *
 * <p>真实 Valkey 服务端未接入（ACL/CLUSTER 命令链路未实测），本测试只锁注册与 type 口径。</p>
 */
class ValkeyOpsPortalTest {

    /**
     * 用户管理器：valkey 别名可达且 type=valkey。
     */
    @Test
    void userManagerResolvesByValkeyAlias() {
        UserManager manager = ServiceProvider.of(UserManager.class)
                .getNewExtension("valkey", "valkey://127.0.0.1:6379");
        assertNotNull(manager, "valkey 别名必须在 UserManager 索引里登记");
        assertEquals("valkey", manager.type());
    }

    /**
     * 集群管理器：valkey 别名可达且 type=valkey。
     */
    @Test
    void clusterManagerResolvesByValkeyAlias() {
        ClusterManager manager = ServiceProvider.of(ClusterManager.class)
                .getNewExtension("valkey", "valkey://127.0.0.1:6379");
        assertNotNull(manager, "valkey 别名必须在 ClusterManager 索引里登记");
        assertEquals("valkey", manager.type());
    }
}
