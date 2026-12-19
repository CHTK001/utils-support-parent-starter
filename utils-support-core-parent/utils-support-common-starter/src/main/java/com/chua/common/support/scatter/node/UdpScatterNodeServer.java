package com.chua.common.support.scatter.node;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.scatter.protocol.ScatterFrame;
import com.chua.common.support.scatter.protocol.ScatterProtocol;
import lombok.extern.slf4j.Slf4j;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * scatter UDP 节点服务端（无连接短报文语义）。
 *
 * <p>基于 {@link DatagramSocket}：收到报文 → 解析帧 → 分派处理 → 原地址回响应。
 * UDP 天然无连接，无长连接维护成本。配置多播组时改用 {@link MulticastSocket}
 * 并加入该组，同时开启 {@code SO_BROADCAST} 以接收自动发现广播帧。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class UdpScatterNodeServer extends AbstractServer {

    private final ScatterNodeHandler handler;
    /**
     * 自动发现多播组地址（空则不加入多播组）
     */
    private final String multicastGroup;
    /**
     * 是否按网卡逐个入组（true 时每块可用 IPv4 网卡各建一个 socket，多网卡才不会漏收）
     */
    private final boolean perInterface;
    /**
     * 多播 TTL（&lt;=0 不设置）
     */
    private final int multicastTtl;
    /**
     * 接收 socket 列表：单 socket 模式 1 个，按网卡模式每块网卡 1 个（共用一个接收 worker 池）
     */
    private final java.util.List<DatagramSocket> sockets = new java.util.ArrayList<>();
    /**
     * workerPool
     */
    private ExecutorService workerPool;
    private volatile boolean running = false;

    /**
     * 构造方法，创建 UdpScatter节点服务端 实例。
     *
     * @param setting 方法入参 setting
     * @param handler 处理器，不允许为 null
     */
    public UdpScatterNodeServer(ServerSetting setting, ScatterNodeHandler handler) {
        this(setting, handler, null);
    }

    /**
     * 构造方法，创建 UdpScatter节点服务端 实例（带自动发现多播组）。
     *
     * @param setting 方法入参 setting
     * @param handler 处理器，不允许为 null
     * @param multicastGroup 多播组地址（如 239.255.0.1），空则不加入多播组
     */
    public UdpScatterNodeServer(ServerSetting setting, ScatterNodeHandler handler, String multicastGroup) {
        this(setting, handler, multicastGroup, false, 0);
    }

    /**
     * 构造方法，创建 UdpScatter节点服务端 实例（多网卡入组）。
     *
     * @param setting        方法入参 setting
     * @param handler        处理器，不允许为 null
     * @param multicastGroup 多播组地址，空则不加入多播组
     * @param perInterface   true 表示每块可用 IPv4 网卡各建一个入组 socket
     * @param multicastTtl   多播 TTL（&lt;=0 不设置）
     */
    public UdpScatterNodeServer(ServerSetting setting, ScatterNodeHandler handler, String multicastGroup,
                                boolean perInterface, int multicastTtl) {
        super(setting);
        this.handler = handler;
        this.multicastGroup = multicastGroup;
        this.perInterface = perInterface;
        this.multicastTtl = multicastTtl;
    }

    @Override
    protected void doStart() {
        rejectStreamEncryption("UDP 数据报没有流式加密通道，请在上层自行加密载荷");
        try {
            createSockets();
            running = true;
            workerPool = Executors.newVirtualThreadPerTaskExecutor();
            for (DatagramSocket socket : sockets) {
                workerPool.submit(() -> receiveLoop(socket));
            }
            log.info("Scatter UdpNodeServer started on {}:{} multicastGroup={} sockets={}",
                    setting.getHost(), setting.getPort(), multicastGroup, sockets.size());
        } catch (Exception e) {
            stopQuietly();
            throw new RuntimeException("UDP 节点服务器启动失败", e);
        }
    }

    /**
     * 创建接收 socket：按网卡模式每块可用 IPv4 网卡各建一个入组 socket（各自指定出站/入组网卡，
     * 否则多播只会在路由表选中的那一块网卡上收到）；否则单 socket。
     */
    private void createSockets() throws Exception {
        if (multicastGroup != null && !multicastGroup.isBlank()) {
            InetAddress group = InetAddress.getByName(multicastGroup.trim());
            if (group.isMulticastAddress()) {
                if (perInterface) {
                    java.util.List<NetworkInterface> nics = joinableInterfaces();
                    for (NetworkInterface nic : nics) {
                        try {
                            sockets.add(createMulticastSocket(group, nic));
                            log.debug("加入多播组: group={} nic={}", multicastGroup, nic.getName());
                        } catch (Exception e) {
                            // 单块网卡不可用不影响其它网卡（虚拟机网卡、VPN 虚拟网卡经常不可入组）
                            log.warn("网卡 {} 加入多播组失败，跳过: {}", nic.getName(), e.getMessage());
                        }
                    }
                    if (!sockets.isEmpty()) {
                        setting.setPort(((DatagramSocket) sockets.get(0)).getLocalPort());
                        return;
                    }
                    log.warn("没有可用网卡加入多播组 {}，退化为普通 UDP", multicastGroup);
                } else {
                    sockets.add(createMulticastSocket(group, null));
                    setting.setPort(sockets.get(0).getLocalPort());
                    return;
                }
            } else {
                log.warn("多播组地址无效（非多播地址），退化为普通 UDP: {}", multicastGroup);
            }
        }
        DatagramSocket ds = new DatagramSocket(new InetSocketAddress(setting.getHost(), setting.getPort()));
        ds.setBroadcast(true);
        sockets.add(ds);
        setting.setPort(ds.getLocalPort());
    }

    /**
     * 可入组的网卡（非回环、已启用、有 IPv4 地址）。
     *
     * @return 网卡列表
     */
    private static java.util.List<NetworkInterface> joinableInterfaces() throws java.net.SocketException {
        java.util.List<NetworkInterface> usable = new java.util.ArrayList<>();
        for (NetworkInterface nic : java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nic.isUp() || nic.isLoopback()) {
                continue;
            }
            boolean hasIpv4 = false;
            for (InterfaceAddress ia : nic.getInterfaceAddresses()) {
                if (ia.getAddress() instanceof Inet4Address) {
                    hasIpv4 = true;
                    break;
                }
            }
            if (hasIpv4) {
                usable.add(nic);
            }
        }
        return usable;
    }

    /**
     * 创建一个已加入多播组的 socket（多网卡时各 socket 绑定同一端口，靠 reuse 共享）。
     *
     * @param group 多播组
     * @param nic   指定网卡（可空）
     * @return 已入组 socket
     * @throws Exception 绑定/入组失败
     */
    private DatagramSocket createMulticastSocket(InetAddress group, NetworkInterface nic) throws Exception {
        MulticastSocket ms = new MulticastSocket(null);
        ms.setReuseAddress(true);
        ms.bind(new InetSocketAddress(setting.getHost(), setting.getPort()));
        ms.setBroadcast(true);
        if (multicastTtl > 0) {
            ms.setTimeToLive(multicastTtl);
        }
        if (nic != null) {
            ms.setNetworkInterface(nic);
            ms.joinGroup(new InetSocketAddress(group, 0), nic);
        } else {
            ms.joinGroup(group);
        }
        return ms;
    }

    /**
     * 单个 socket 的接收Loop（worker 池共享，每 socket 一条）。
     *
     * @param socket 接收 socket
     */
    private void receiveLoop(DatagramSocket socket) {
        byte[] buffer = new byte[65536];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                final byte[] data = java.util.Arrays.copyOf(packet.getData(), packet.getLength());
                final InetSocketAddress sender = new InetSocketAddress(packet.getAddress(), packet.getPort());
                workerPool.submit(() -> {
                    try {
                        // 帧鉴权：验签并剥离签名尾部，失败丢弃（fail-closed）
                        byte[] verified = handler.verifyFrame(data);
                        if (verified == null) {
                            return;
                        }
                        ScatterFrame frame = ScatterFrame.decode(verified);
                        byte[] signed = handler.signFrame(handler.handle(frame, sender));
                        // 回包必须从收到该包的 socket 发出（多播入组地址与源地址可能不同网卡）
                        socket.send(new DatagramPacket(signed, signed.length, sender));
                    } catch (Exception e) {
                        log.debug("UDP 帧处理异常: {}", e.getMessage());
                    }
                });
            } catch (Exception e) {
                if (running) {
                    log.debug("UDP 接收异常: {}", e.getMessage());
                }
            }
        }
    }

    @Override
    protected void doStop() {
        running = false;
        stopQuietly();
        if (workerPool != null) {
            workerPool.shutdownNow();
        }
        log.info("Scatter UdpNodeServer stopped");
    }

    /**
     * 关闭全部接收 socket（启动失败与停机共用）。
     */
    private void stopQuietly() {
        for (DatagramSocket socket : sockets) {
            try {
                socket.close();
            } catch (Exception ignored) {
                // 关闭失败不影响停机
            }
        }
        sockets.clear();
    }

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.UDP;
    }
}