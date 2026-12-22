package com.chua.common.support.network.link;

import com.chua.common.support.nativeapi.NativeServices;

import java.io.IOException;
import java.util.Objects;

/**
 * 链路层原始帧 socket 门户（类似 {@link java.net.DatagramSocket} 的收发接口）。
 *
 * <p>本接口与 {@link LinkAddress} / {@link LinkFrame} / {@link LinkVlanTag} /
 * {@link LinkDevice} / {@link LinkSocketOptions} / {@link LinkEtherType} 均位于
 * common-starter，调用方只依赖 common 即可编译；具体的原生原始套接字实现由
 * {@code utils-support-native-link} 通过 {@link LinkSocketProvider} SPI（别名 {@code native}）
 * 提供，缺失时 {@link #isAvailable()} 返回 {@code false}，{@link #open(LinkSocketOptions)}
 * 抛出可读 {@link IOException}，不静默伪装成功。</p>
 *
 * <p>当前原生实现基于 Linux {@code AF_PACKET} 原始套接字，需要 {@code CAP_NET_RAW} 或 root；
 * Windows / macOS 明确报告不支持。纯 Java 对象（MAC / 帧 / VLAN / 网卡枚举）在所有平台可用。</p>
 *
 * <p>用法与传统 socket 类似：</p>
 * <pre>{@code
 * LinkSocketOptions options = LinkSocketOptions.builder()
 *         .deviceName("eth0")
 *         .etherType(LinkEtherType.ARP)
 *         .promiscuous(false)
 *         .readTimeoutMillis(1000)
 *         .build();
 * try (LinkSocket socket = LinkSocket.open(options)) {
 *     socket.send(LinkAddress.BROADCAST, LinkEtherType.ARP, arpPayload);
 *     LinkFrame reply = socket.receive();
 *     if (reply != null) {
 *         System.out.println(reply);
 *     }
 * }
 * }</pre>
 *
 * <p>发送与接收线程可并发调用；{@link #close()} 幂等，并会让阻塞中的接收尽快返回失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface LinkSocket extends AutoCloseable {

    /**
     * 当前平台是否可用链路层原始 socket。
     *
     * <p>只有 classpath 中存在可用的 {@link LinkSocketProvider} 实现（通常为
     * {@code utils-support-native-link}）且原生库加载成功、平台受支持时才返回 {@code true}。</p>
     *
     * @return 原生库已加载且平台受支持时返回 true
     */
    static boolean isAvailable() {
        return NativeServices.get(LinkSocketProvider.class) != null;
    }

    /**
     * 打开链路层原始 socket。
     *
     * @param options 打开参数
     * @return 已打开的 socket
     * @throws IOException 平台不支持、原生库未加载或未引入实现、网卡不存在、权限不足或系统调用失败
     */
    static LinkSocket open(LinkSocketOptions options) throws IOException {
        Objects.requireNonNull(options, "options");
        LinkSocketProvider provider = NativeServices.get(LinkSocketProvider.class);
        if (provider == null) {
            throw new IOException("链路层原生库不可用或当前平台不支持（仅 Linux AF_PACKET 原始 socket 可用；"
                    + "请引入 utils-support-native-link 并具备 root/CAP_NET_RAW）");
        }
        return provider.open(options);
    }

    /**
     * 获取打开参数。
     *
     * @return 选项
     */
    LinkSocketOptions options();

    /**
     * 获取绑定的网卡描述。
     *
     * @return 网卡
     */
    LinkDevice device();

    /**
     * 本地 MAC 地址。
     *
     * @return 网卡 MAC；网卡没有硬件地址时返回 null
     */
    default LinkAddress localAddress() {
        LinkDevice device = device();
        return device == null ? null : device.macAddress();
    }

    /**
     * 是否已关闭。
     *
     * @return 已关闭返回 true
     */
    boolean isClosed();

    /**
     * 发送链路层帧。
     *
     * @param frame 完整以太网帧
     * @throws IOException 发送失败或 socket 已关闭
     */
    void send(LinkFrame frame) throws IOException;

    /**
     * 便捷发送：自动以本机网卡 MAC 作为源地址构造并发送帧。
     *
     * @param destination 目的 MAC
     * @param etherType   EtherType
     * @param payload     载荷
     * @throws IOException 发送失败或 socket 已关闭
     */
    default void send(LinkAddress destination, int etherType, byte[] payload) throws IOException {
        Objects.requireNonNull(destination, "destination");
        LinkAddress source = localAddress();
        send(new LinkFrame(destination, source == null ? LinkAddress.ZERO : source, etherType, payload));
    }

    /**
     * 使用打开时的默认超时接收一帧。
     *
     * @return 帧；超时返回 null
     * @throws IOException 接收失败或 socket 已关闭
     */
    default LinkFrame receive() throws IOException {
        return receive(options().readTimeoutMillis());
    }

    /**
     * 接收一帧。
     *
     * @param timeoutMillis 超时毫秒；0 表示无限等待，大于 0 为超时时间
     * @return 帧；超时返回 null
     * @throws IOException 接收失败、socket 已关闭或收到的帧无法解析
     */
    LinkFrame receive(int timeoutMillis) throws IOException;

    /**
     * 动态开启或关闭混杂模式。
     *
     * @param enabled 是否开启
     * @throws IOException 设置失败或 socket 已关闭
     */
    void setPromiscuous(boolean enabled) throws IOException;

    /**
     * 关闭 socket（幂等）。
     *
     * @throws IOException 关闭原生句柄失败
     */
    @Override
    void close() throws IOException;
}
