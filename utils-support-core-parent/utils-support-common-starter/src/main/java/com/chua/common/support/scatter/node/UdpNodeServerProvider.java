package com.chua.common.support.scatter.node;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.spi.annotations.Spi;

/**
 * UDP 节点服务端（{@code UdpScatterNodeServer}，多播组取 {@code setting.multicastGroup}）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("udp")
public class UdpNodeServerProvider implements ScatterNodeServerProvider {

    @Override
    public String protocol() {
        return "udp";
    }

    @Override
    public ScatterNodeServer create(ScatterSetting setting, ScatterNodeHandler handler) {
        return new ScatterNodeServerAdapter(
                new UdpScatterNodeServer(serverSetting(setting), handler, setting.getMulticastGroup(),
                        setting.isMulticastPerInterface(), setting.getMulticastTtl()), setting);
    }
}
