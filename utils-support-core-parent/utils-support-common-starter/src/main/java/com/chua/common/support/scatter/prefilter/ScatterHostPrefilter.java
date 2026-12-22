package com.chua.common.support.scatter.prefilter;

import java.util.List;

/**
 * scatter 候选主机预过滤门户（route 模式专用）。
 *
 * <p>网段扫描的代价几乎全在「不可达地址要等满超时」上：/24 有 254 个地址，
 * 真正在线的通常只有几十台，剩下两百台每轮都在白等。预过滤的作用是在进入
 * 逐台 TCP 探活之前，先按「链路层是否真的存在」剔掉明显离线的地址，
 * 把候选集缩小到几十台——它只减不增，且**永远不能作为「在线」的证据**：
 * 真正的可达性判定仍然由 TCP 探活完成。</p>
 *
 * <p><b>为什么必须 fail-open</b>：ARP 只在同一广播域内有效。跨 VLAN、跨路由的
 * peer 在邻居表里根本不会出现，若按「不在表里就剔除」直接生效，会把真实对端
 * 全部丢掉且不报任何错。因此契约规定：实现返回空集表示「无法判断」，
 * 调用方必须保留原始候选集并继续走 TCP 探活。</p>
 *
 * <p>实现按名取用（{@code ServiceProvider.of(ScatterHostPrefilter.class).getExtension(name)}）：
 * 内置/默认实现是 {@code none}（不过滤）；{@code arp} 由
 * {@code utils-support-native-link} 基于 common 的 {@code LinkSocket} 门户
 * （{@code com.chua.common.support.network.link.LinkSocket}，AF_PACKET 原始帧实现）提供，
 * 制品缺失或平台不支持时按名取不到即自动跳过。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ScatterHostPrefilter {

    /**
     * 实现名（与 SPI 索引别名一致）。
     *
     * @return 实现名
     */
    String name();

    /**
     * 当前环境下是否可用（例如邻居表不可读、平台不支持时返回 {@code false}）。
     *
     * @return true 表示可用
     */
    default boolean available() {
        return true;
    }

    /**
     * 过滤候选主机（只减不增）。
     *
     * <p><b>必须 fail-open</b>：无法判断时返回空列表，调用方据此保留原始候选集。
     * 实现不得因为「拿不到信息」而把所有主机判为离线。</p>
     *
     * @param request 过滤请求
     * @return 缩小后的候选主机（保持入参顺序）；空列表表示「无法判断，请保留原集」
     */
    List<String> filter(ScatterPrefilterRequest request);
}
