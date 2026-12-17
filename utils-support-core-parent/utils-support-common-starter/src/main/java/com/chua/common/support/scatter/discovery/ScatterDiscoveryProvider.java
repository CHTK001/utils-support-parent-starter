package com.chua.common.support.scatter.discovery;

import com.chua.common.support.scatter.ScatterSetting;

/**
 * scatter 发现提供者 SPI。
 *
 * <p>scatter 核心只按本接口选择与创建发现实现，不 import 任何具体协议
 * （DNS / 多播 / 网段扫描）的类型；新增发现方式 = 新增一个实现 + 索引一行。</p>
 *
 * <p>选择顺序：显式 {@link ScatterSetting#getDiscovery()} 命中优先；否则按
 * {@link #order()} 升序找第一个 {@link #supports(ScatterSetting)} 为 true 的实现；
 * 全部不命中时回落内置的 {@code route}（tcp 网段 gossip）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ScatterDiscoveryProvider {

    /**
     * 当前配置是否由本实现处理。
     *
     * @param setting scatter 配置
     * @return true 表示由本实现处理
     */
    boolean supports(ScatterSetting setting);

    /**
     * 创建发现实现。
     *
     * @param setting scatter 配置
     * @return 发现实现
     */
    AbstractScatterDiscovery create(ScatterSetting setting);

    /**
     * 选择顺序（值越小越优先）；内置顺序 seed(0) &lt; dns(5) &lt; udp(10) &lt; route(MAX)。
     *
     * @return 顺序值
     */
    default int order() {
        return 0;
    }
}
