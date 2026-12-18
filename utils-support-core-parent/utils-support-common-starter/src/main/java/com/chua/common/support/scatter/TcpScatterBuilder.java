package com.chua.common.support.scatter;

/**
 * TCP scatter 构建器：**定向发现专用**（seed 引导 / 同端口网段 gossip）。
 *
 * <p>TCP 通过「固定且一致的组网端口」做 seed 引导或子网 gossip 扫描；广播/多播参数
 * 由 {@link UdpScatterBuilder} 负责，本类显式拒绝 {@code multicastGroup(...)}，
 * 避免把广播配置写到 TCP 上。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class TcpScatterBuilder extends ScatterBuilder<TcpScatterBuilder> {

    private static final String PROTOCOL_TCP = "tcp";

    /**
     * 构造方法，创建 TcpScatterBuilder 实例。
     */
    public TcpScatterBuilder() {
        super(PROTOCOL_TCP);
    }

    /**
     * 构造方法，创建 TcpScatterBuilder 实例。
     *
     * @param setting 方法入参 setting
     */
    public TcpScatterBuilder(ScatterSetting setting) {
        super(PROTOCOL_TCP, setting);
    }

    @Override
    public TcpScatterBuilder multicastGroup(String multicastGroup) {
        throw new UnsupportedOperationException(
                "multicastGroup 仅 UDP 广播/多播发现使用；TCP 请用 seeds(...) 或 subnet(...)");
    }
}

