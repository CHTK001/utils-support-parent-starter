package com.chua.common.support.scatter.node;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.scatter.ScatterSetting;

/**
 * scatter 节点服务端（传输层）提供者 SPI。
 *
 * <p>scatter 核心只按本接口选择节点服务端，不硬编码 tcp/udp 实现；
 * 新增传输（如 vertx-tcp、kcp）＝新增一个实现 + 索引一行。</p>
 *
 * <p>选择顺序：显式 {@code setting.nodeServerName} 命中优先，否则按
 * {@code setting.protocol}（{@code tcp} / {@code udp}）取同名实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ScatterNodeServerProvider {

    /**
     * 传输协议名（同时作为 SPI 别名，如 {@code tcp} / {@code udp}）。
     *
     * @return 协议名
     */
    String protocol();

    /**
     * 创建节点服务端。
     *
     * @param setting scatter 配置
     * @param handler 帧处理器
     * @return 节点服务端
     */
    ScatterNodeServer create(ScatterSetting setting, ScatterNodeHandler handler);

    /**
     * 由 scatter 配置推导通用服务端配置（host / port / protocol / backlog / readTimeout）。
     *
     * @param setting scatter 配置
     * @return 服务端配置
     */
    default ServerSetting serverSetting(ScatterSetting setting) {
        ServerSetting serverSetting = ServerSetting.defaults();
        serverSetting.setHost(setting.getHost());
        serverSetting.setPort(setting.getPort());
        serverSetting.setProtocol(setting.getProtocol());
        serverSetting.setBacklog(2048);
        // 缩短 readTimeout：与 scatter timeoutMillis 一致，确保健康检查能快速检测到对端下线
        serverSetting.setReadTimeout((int) Math.min(setting.getTimeoutMillis(), 3000L));
        return serverSetting;
    }
}
