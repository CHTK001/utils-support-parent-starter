package com.chua.common.support.scatter.example;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;

import java.util.Collection;
import java.util.Map;

/**
 * scatter 完整示例：双节点经种子入网，登记业务端点、读池、选路、订阅变更、优雅离网。
 *
 * <p>节点 A 为引导节点（组网端口 19901，autoDiscovery=false）；节点 B 经
 * {@code seeds("127.0.0.1:19901")} 指向 A 的组网端口入网。组网控制面条目由各节点
 * {@code start()} 内部 {@code registerSelf()} 自注册（{@code serverId=nodeId}，tcp，组网端口），
 * 本例只额外登记业务端点条目 {@code serverId=nodeId+":http"}（http，业务端口），两组条目分开、互不覆盖；
 * 双节点经种子互见的前提是两组条目都经同一服务表同步。</p>
 */
public final class ScatterCompleteExample {

    private ScatterCompleteExample() {
    }

    public static void main(String[] args) throws Exception {
        Scatter a = ScatterBuilder.tcp()
                .nodeId("node-a@127.0.0.1:19901")
                .groupId("demo-group")
                .host("127.0.0.1")
                .port(19901)
                .servicePath("/demo-service")
                .autoDiscovery(false)
                .persistenceEnabled(false)
                .autoDiscoveryInterval(1000)
                .timeoutMillis(5000)
                .build();
        Scatter b = null;
        try {
            a.start();

            b = ScatterBuilder.tcp()
                    .nodeId("node-b@127.0.0.1:19902")
                    .groupId("demo-group")
                    .host("127.0.0.1")
                    .port(19902)
                    .servicePath("/demo-service")
                    .seeds("127.0.0.1:19901")
                    .persistenceEnabled(false)
                    .autoDiscoveryInterval(1000)
                    .timeoutMillis(5000)
                    .build();
            b.start();

            a.discovery().registerService("/demo-service", businessEndpoint(
                    "node-a@127.0.0.1:19901", 18080, "/demo-service"));
            b.discovery().registerService("/demo-service", businessEndpoint(
                    "node-b@127.0.0.1:19902", 18081, "/demo-service"));

            // 订阅后续变更（在读全量前订阅，避免收敛期事件丢失的误判以全量回读为准）
            a.discovery().subscribe("/demo-service", (serverName, discovery, event) -> System.out.println(
                    "changed: " + event + " " + serverName + " "
                            + (discovery == null ? "null" : discovery.getServerId())));

            // 等种子同步收敛（本机回环首轮发现约数秒）
            Thread.sleep(8000);

            Collection<Discovery> all = a.discovery().getServiceAll("/demo-service");
            System.out.println("A sees " + all.size() + " services");
            for (Discovery d : all) {
                System.out.println("  " + d.getServerId() + " " + d.getProtocol()
                        + " " + d.getHost() + ":" + d.getPort());
            }
            Discovery picked = a.discovery().getService("/demo-service", "weight", "http");
            System.out.println("picked=" + (picked == null ? "null" : picked.getServerId()));
            System.out.println("A meshPort=" + a.getPort() + " B meshPort=" + b.getPort());

            // 优雅离网：先广播 LEAVE 再关，对端立即剔除
            b.discovery().leave();
            b.close();
            b = null;
            Thread.sleep(2000);
            System.out.println("after B leave, A sees "
                    + a.discovery().getServiceAll("/demo-service").size() + " services");
        } finally {
            if (b != null) {
                b.discovery().leave();
                b.close();
            }
            a.discovery().leave();
            a.close();
        }
    }

    private static Discovery businessEndpoint(String nodeId, int businessPort, String servicePath) {
        return Discovery.builder()
                .serverId(nodeId + ":http")
                .scatterId("demo-group")
                .protocol("http")
                .host("127.0.0.1")
                .port(businessPort)
                .uriSpec(servicePath)
                .weight(1.0)
                .metadata(Map.of(
                        "context-path", "",
                        "node-id", nodeId,
                        "owner-node-id", nodeId))
                .build();
    }
}
