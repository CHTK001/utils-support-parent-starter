package com.chua.zookeeper.support.manage;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider;
import com.chua.datasource.support.middleware.zookeeper.ZookeeperManageTarget;
import com.chua.datasource.support.middleware.zookeeper.ZookeeperTestResult;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ZookeeperManageProvider} 门户测试：ZK 管理面注册与空主机显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code zookeeper} 实现。真实节点读写需真实
 * ZooKeeper 集群（C 级，本机无服务器），本类只断言离线可证结论：
 * 注册表、Target 规整（默认端口、hosts 解析）、空主机时 {@code test}
 * 回 {@code connected=false}、{@code tree} 显式抛 {@code IllegalStateException}、
 * 未知实现回 {@code null}。真实节点读写标未实测。</p>
 */
class ZookeeperManageProviderTest {

    private static ZookeeperManageTarget emptyTarget() {
        return new ZookeeperManageTarget(0, "probe", "", 0, "", "", "", "");
    }

    @Test
    void zookeeperProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(ZookeeperManageProvider.class).getExtensions();
        assertTrue(names.contains("ZOOKEEPER"), "注册表必须含 ZOOKEEPER，实际 " + names);
        ZookeeperManageProvider provider = ServiceProvider.of(ZookeeperManageProvider.class).getExtension("zookeeper");
        assertNotNull(provider);
        assertEquals(ZookeeperManageProviderImpl.class, provider.getClass());
        assertEquals("zookeeper", provider.name());
        assertNull(ServiceProvider.of(ZookeeperManageProvider.class).getExtension("no-such-zk"),
                "未知实现必须返回 null");
    }

    @Test
    void targetDefaultsAreNormalized() {
        ZookeeperManageTarget empty = emptyTarget();
        assertEquals(2181, empty.effectivePort(), "未填端口必须取默认 2181");
        assertTrue(empty.hosts().isEmpty(), "空主机必须解析为空节点列表");
        assertEquals("", empty.connectString(), "空主机连接串必须为空串");

        ZookeeperManageTarget multi = new ZookeeperManageTarget(0, "probe", "zk1,zk2:2183", 2181, "", "", "", "");
        assertEquals(java.util.List.of("zk1:2181", "zk2:2183"), multi.hosts(),
                "多节点必须补默认端口且保留显式端口");
    }

    @Test
    void testWithEmptyHostReportsDisconnected() {
        ZookeeperManageProvider provider = ServiceProvider.of(ZookeeperManageProvider.class).getExtension("zookeeper");
        assertNotNull(provider);
        ZookeeperTestResult result = provider.test(emptyTarget());
        assertNotNull(result);
        assertFalse(result.connected(), "空主机必须回 connected=false");
        assertNotNull(result.message(), "失败原因必须可读");
    }

    @Test
    void treeWithEmptyHostFailsExplicitly() {
        ZookeeperManageProvider provider = ServiceProvider.of(ZookeeperManageProvider.class).getExtension("zookeeper");
        assertNotNull(provider);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> provider.tree(emptyTarget(), "/"),
                "空主机浏览必须显式失败，不得返回空树冒充无节点");
        assertTrue(thrown.getMessage().contains("probe"),
                "失败信息必须点名数据源，实际 " + thrown.getMessage());
    }
}
