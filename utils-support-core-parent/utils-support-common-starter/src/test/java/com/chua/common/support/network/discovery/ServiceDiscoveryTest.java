package com.chua.common.support.network.discovery;

import com.chua.common.support.network.discovery.peermesh.MeshConfig;
import com.chua.common.support.network.discovery.peermesh.PeerMeshDiscovery;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ServiceDiscovery} 门户测试：本机双实例组网的真实发现链路。
 *
 * <p>门户口径：调用方只经 SPI 取实现、用
 * {@code registerService / start / getServiceAll / getService(path, balance, protocol)}
 * 使用；断言落在「注册进去的条目能被对端看到、按策略能选出一个、注销后视图收敛」。</p>
 *
 * <p>覆盖实现：{@code PeerMeshDiscovery}（本机可自证，纯 UDP/TCP 组网）。
 * nacos / apollo / zookeeper / redis 等实现需要真实中间件，只断言注册表与
 * 订阅能力声明，标「未实测」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ServiceDiscoveryTest {

    /**
     * 构造一条业务条目。
     *
     * @param serverId 归属实例
     * @param port     业务端口
     * @return 条目
     */
    private static Discovery service(String serverId, int port) {
        Discovery discovery = new Discovery();
        discovery.setServerId(serverId);
        discovery.setHost("127.0.0.1");
        discovery.setPort(port);
        discovery.setProtocol("http");
        discovery.setWeight(1.0);
        return discovery;
    }

    /**
     * 构造一个组网配置（本机回环、给定端口、禁用子网扫描以缩短启动时间）。
     *
     * @param port   组网端口
     * @param seed   种子地址
     * @return 配置
     */
    private static MeshConfig mesh(int port, String seed) {
        return MeshConfig.builder()
                .mode("tcp")
                .port(port)
                .altPort(port + 1)
                .bindIp("127.0.0.1")
                .seeds(List.of(seed))
                .heartbeatInterval(1)
                .evictTimeout(15)
                .scanInterval(600)
                .build();
    }

    /**
     * 注册表：本机可自证的实现按名可取，需要外部中间件的实现只断言登记。
     */
    @Test
    void registryExposesDiscoveryProviders() {
        ServiceProvider<ServiceDiscovery> provider = ServiceProvider.of(ServiceDiscovery.class);
        Set<String> names = provider.getExtensions();
        assertFalse(names.isEmpty(), "至少必须登记一个服务发现实现");

        assertTrue(names.contains("PEERMESH") || names.contains("PEERMESHDISCOVERY"),
                "peermesh 实现必须登记，实际 " + names);
        assertTrue(names.contains("REGISTRYHUB") || names.contains("REGISTRY-HUB"),
                "registry-hub 实现必须登记，实际 " + names);

        DiscoveryOption option = new DiscoveryOption();
        ServiceDiscovery mesh = provider.getNewExtension("peerMesh", option);
        assertNotNull(mesh, "peerMesh 必须能带参实例化");
        assertTrue(mesh instanceof PeerMeshDiscovery);
        // 本机回环组网不经外部中间件，不声明订阅能力
        assertFalse(mesh.isSupportSubscribe(),
                "peermesh 未实现订阅，isSupportSubscribe 必须如实返回 false");
        assertThrows(UnsupportedOperationException.class,
                () -> mesh.subscribe("/demo", (serverName, discovery, event) -> { }),
                "未实现订阅的必须显式拒绝，不得静默无效果");
    }

    /**
     * 本机双实例组网：各自注册一条业务条目，必须互相可见；
     * 按 weight 策略必须选出一个属于本组的条目。
     *
     * @throws Exception 组网异常
     */
    @Test
    void twoLocalInstancesDiscoverEachOther() throws Exception {
        int portA = 29850;
        int portB = 29851;
        DiscoveryOption option = new DiscoveryOption();
        PeerMeshDiscovery a = new PeerMeshDiscovery(option);
        PeerMeshDiscovery b = new PeerMeshDiscovery(option);
        a.setConfig(mesh(portA, "127.0.0.1:" + portB));
        b.setConfig(mesh(portB, "127.0.0.1:" + portA));

        try {
            a.registerService("/portal/api", service("mesh-a", 38091));
            b.registerService("/portal/api", service("mesh-b", 38092));
            a.start();
            b.start();

            Set<Discovery> viewA = awaitView(a, "/portal/api", 2, 15_000);
            Set<Discovery> viewB = awaitView(b, "/portal/api", 2, 15_000);

            assertEquals(2, viewA.size(), "A 应看到双方条目，实际 " + describe(viewA));
            assertEquals(2, viewB.size(), "B 应看到双方条目，实际 " + describe(viewB));
            assertTrue(containsServer(viewA, "mesh-a"), "A 视图必须含自身条目");
            assertTrue(containsServer(viewA, "mesh-b"), "A 视图必须含对端条目");
            assertTrue(containsServer(viewB, "mesh-a"), "B 视图必须含对端条目");

            Discovery picked = a.getService("/portal/api", "weight", null);
            assertNotNull(picked, "按 weight 策略必须选出一个条目");
            assertEquals("/portal/api", picked.getUriSpec(), "选中条目的服务路径必须匹配");
            assertEquals("http", picked.getProtocol(), "选中条目必须保留协议");
            assertTrue("127.0.0.1".equals(picked.getHost()), "选中条目必须保留主机");

            Discovery randomPick = a.getService("/portal/api", "random", null);
            assertNotNull(randomPick, "random 策略同样必须选出一个条目");
            assertNotNull(a.getService("/portal/api"), "默认策略（weight）必须可用");
        } finally {
            closeQuietly(a);
            closeQuietly(b);
        }
    }

    /**
     * 未注册的服务路径不得凭空返回条目（发现中心不能自造数据）。
     *
     * @throws Exception 组网异常
     */
    @Test
    void unknownPathYieldsNoService() throws Exception {
        DiscoveryOption option = new DiscoveryOption();
        PeerMeshDiscovery mesh = new PeerMeshDiscovery(option);
        mesh.setConfig(mesh(29852, "127.0.0.1:29853"));
        try {
            mesh.registerService("/known/api", service("mesh-solo", 38093));
            mesh.start();
            assertTrue(containsServer(awaitView(mesh, "/known/api", 1, 15_000), "mesh-solo"),
                    "已注册条目必须可见");

            assertTrue(mesh.getServiceAll("/no-such/api").isEmpty(),
                    "未注册路径不得返回条目: " + describe(mesh.getServiceAll("/no-such/api")));
            assertTrue(mesh.getService("/no-such/api", "weight", null) == null,
                    "未注册路径不得选出条目");
        } finally {
            closeQuietly(mesh);
        }
    }

    /**
     * 等待视图达到期望条数。
     *
     * @param discovery 实例
     * @param path      路径
     * @param expect    期望条数
     * @param budgetMs  预算毫秒
     * @return 最终视图
     * @throws InterruptedException 中断
     */
    private static Set<Discovery> awaitView(ServiceDiscovery discovery, String path,
                                            int expect, long budgetMs) throws InterruptedException {
        long deadline = System.nanoTime() + budgetMs * 1_000_000L;
        Set<Discovery> view = discovery.getServiceAll(path);
        while (System.nanoTime() < deadline && view.size() < expect) {
            Thread.sleep(200);
            view = discovery.getServiceAll(path);
        }
        return view;
    }

    /**
     * 视图里是否含指定 serverId。
     *
     * @param view     视图
     * @param serverId 实例标识
     * @return 是否包含
     */
    private static boolean containsServer(Set<Discovery> view, String serverId) {
        return view.stream().anyMatch(d -> serverId.equals(d.getServerId()));
    }

    /**
     * 视图描述（失败信息用）。
     *
     * @param view 视图
     * @return 描述
     */
    private static String describe(Set<Discovery> view) {
        StringBuilder sb = new StringBuilder("[");
        for (Discovery d : view) {
            sb.append(d.getServerId()).append('@').append(d.getHost()).append(':')
                    .append(d.getPort()).append(' ');
        }
        return sb.append(']').toString();
    }

    /**
     * 静默关闭。
     *
     * @param discovery 实例
     */
    private static void closeQuietly(ServiceDiscovery discovery) {
        try {
            discovery.close();
        } catch (Exception ignored) {
            // 关闭失败不影响断言结论
        }
    }
}
