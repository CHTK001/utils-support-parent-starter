package com.chua.kcp.support.scatter;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.node.ScatterNodeServer;
import com.chua.common.support.scatter.node.ScatterNodeServerProvider;
import com.chua.common.support.spi.annotations.Spi;

/**
 * KCP 节点服务端提供者（SPI 别名 {@code kcp}）。
 *
 * <p>引入 {@code utils-support-kcp-starter} 并把协议设为 {@code kcp} 即启用；
 * 未引入时 {@code ScatterBuilder} 会按历史行为回落 tcp 节点服务端。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("kcp")
public class KcpNodeServerProvider implements ScatterNodeServerProvider {

    @Override
    public String protocol() {
        return "kcp";
    }

    @Override
    public ScatterNodeServer create(ScatterSetting setting, ScatterNodeHandler handler) {
        return new KcpScatterNodeServer(serverSetting(setting), handler);
    }
}
