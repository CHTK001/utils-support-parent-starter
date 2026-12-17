package com.chua.common.support.scatter.node;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.spi.annotations.Spi;

/**
 * TCP 节点服务端（{@code ScatterTcpNodeServer}）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("tcp")
public class TcpNodeServerProvider implements ScatterNodeServerProvider {

    @Override
    public String protocol() {
        return "tcp";
    }

    @Override
    public ScatterNodeServer create(ScatterSetting setting, ScatterNodeHandler handler) {
        return new ScatterNodeServerAdapter(
                new ScatterTcpNodeServer(serverSetting(setting), handler), setting);
    }
}
