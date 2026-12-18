package com.chua.common.support.scatter;

/**
 * UDP scatter 构建器：**广播/多播发现专用**。
 *
 * <p>UDP 的定位是「局域网零配置广播」：不扫网段、不做 seed 引导。因此本类显式拒绝
 * {@code seeds(...)} 与 {@code subnet(...)}（那是 TCP 的定向/seed 发现语义），
 * 避免用户把两种发现模式混配；需要定向同步请改用 {@link TcpScatterBuilder}
 * 或 DNS 发现（{@code DnsScatterBuilder}）。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class UdpScatterBuilder extends ScatterBuilder<UdpScatterBuilder> {

    private static final String PROTOCOL_UDP = "udp";

    /**
     * 构造方法，创建 UdpScatterBuilder 实例。
     */
    public UdpScatterBuilder() {
        super(PROTOCOL_UDP);
    }

    /**
     * 构造方法，创建 UdpScatterBuilder 实例。
     *
     * @param setting 方法入参 setting
     */
    public UdpScatterBuilder(ScatterSetting setting) {
        super(PROTOCOL_UDP, setting);
    }

    @Override
    public UdpScatterBuilder seeds(String... addresses) {
        throw new UnsupportedOperationException(
                "UDP 是广播/多播发现，不支持 seeds 引导；需要 seed 请用 TcpScatterBuilder 或 DnsScatterBuilder");
    }

    @Override
    public UdpScatterBuilder seeds(java.util.List<String> addresses) {
        throw new UnsupportedOperationException(
                "UDP 是广播/多播发现，不支持 seeds 引导；需要 seed 请用 TcpScatterBuilder 或 DnsScatterBuilder");
    }

    @Override
    public UdpScatterBuilder subnet(String subnet) {
        throw new UnsupportedOperationException(
                "UDP 不做网段扫描（广播/多播直达），subnet 仅 TcpScatterBuilder 支持");
    }
}

