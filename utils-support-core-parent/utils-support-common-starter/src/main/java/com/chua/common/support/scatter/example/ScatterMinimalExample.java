package com.chua.common.support.scatter.example;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;

import java.util.Collection;

/**
 * scatter 最简示例：零配置启动组网，只读回内部自注册的控制面条目。
 *
 * <p>{@code groupId/host/port/servicePath/autoDiscovery/persistenceEnabled/nodeId}
 * 全部走 utils 缺省（{@code default / 0.0.0.0 / 0=系统分配 / /scatter / true / true}，
 * {@code nodeId} 未配置时由节点服务端在 {@code start()} 时生成），调用方不逐项写死。
 * {@code start()} 内部已通过 {@code registerSelf()} 登记控制面条目
 * （{@code serverId=nodeId}、{@code protocol=tcp}、组网端口），本例不再额外登记业务端点；
 * 业务 HTTP 端点登记是完整例 / Spring 装配层的事，与控制面自注册是两组条目。</p>
 *
 * <p>只依赖 utils 层 {@link ScatterBuilder}，不需要 Spring。自动发现要求各节点固定一致端口，
 * 真要多节点自动发现时再显式固定 {@code port(...)}；本例只验证单节点零配置启动与自注册可见。</p>
 */
public final class ScatterMinimalExample {

    private ScatterMinimalExample() {
    }

    public static void main(String[] args) throws Exception {
        Scatter scatter = ScatterBuilder.tcp().build();
        try {
            scatter.start();

            Collection<Discovery> all = scatter.discovery().getServiceAll("/scatter");
            System.out.println("members=" + all.size());
            for (Discovery d : all) {
                System.out.println("  " + d.getServerId() + " " + d.getProtocol()
                        + " " + d.getHost() + ":" + d.getPort());
            }
            System.out.println("meshPort=" + scatter.getPort());
        } finally {
            scatter.discovery().leave();
            scatter.close();
        }
    }
}
