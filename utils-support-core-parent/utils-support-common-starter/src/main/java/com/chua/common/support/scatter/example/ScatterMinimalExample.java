package com.chua.common.support.scatter.example;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;

import java.util.Collection;
import java.util.Map;

/**
 * scatter 最简示例：单节点零配置起组网，登记自身业务端点后读回池内条目。
 *
 * <p>只依赖 utils 层 {@link ScatterBuilder}，不需要 Spring。端口固定 19901
 * 是为了让同机多节点/后续种子入网可定位；生产里自动发现要求各节点端口一致。</p>
 */
public final class ScatterMinimalExample {

    private ScatterMinimalExample() {
    }

    public static void main(String[] args) throws Exception {
        Scatter scatter = ScatterBuilder.tcp()
                .nodeId("demo@127.0.0.1:19901")
                .groupId("demo-group")
                .host("127.0.0.1")
                .port(19901)
                .servicePath("/demo-service")
                .autoDiscovery(false)
                .persistenceEnabled(false)
                .build();
        try {
            scatter.start();
            scatter.discovery().registerService("/demo-service", Discovery.builder()
                    .serverId("demo@127.0.0.1:19901:http")
                    .scatterId("demo-group")
                    .protocol("http")
                    .host("127.0.0.1")
                    .port(18080)
                    .uriSpec("/demo-service")
                    .weight(1.0)
                    .metadata(Map.of("context-path", "", "node-id", "demo@127.0.0.1:19901"))
                    .build());

            Collection<Discovery> all = scatter.discovery().getServiceAll("/demo-service");
            System.out.println("members=" + all.size());
            for (Discovery d : all) {
                System.out.println("  " + d.getServerId() + " " + d.getProtocol()
                        + " " + d.getHost() + ":" + d.getPort());
            }
            Discovery picked = scatter.discovery().getService("/demo-service", "weight", "http");
            System.out.println("picked=" + (picked == null ? "null" : picked.getServerId()));
            System.out.println("meshPort=" + scatter.getPort());
        } finally {
            scatter.discovery().leave();
            scatter.close();
        }
    }
}
