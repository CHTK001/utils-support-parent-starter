package com.chua.common.support.scatter.discovery;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.ScatterContext;
import com.chua.common.support.scatter.ScatterNode;
import com.chua.common.support.scatter.ScatterResult;
import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.scatter.ScatterSyncHelper;
import com.chua.common.support.scatter.protocol.ScatterFrame;
import com.chua.common.support.scatter.protocol.ScatterProtocol;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import com.chua.common.support.utils.CollectionUtils;

/**
 * UDP 自动发现：多播 + 广播宣告。
 *
 * <p>protocol=udp 时的自动发现实现：每轮把本地全量服务表以 DISC 帧向
 * 广播地址（255.255.255.255）与多播组（{@code multicastGroup}）各宣告一次，
 * 收到 DISC 的节点合并表内同分组条目（见 {@link AbstractScatterDiscovery#handle}），
 * 无需逐台探测。新节点入网即被全网感知，天然适配局域网零配置场景。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class UdpBroadcastDiscovery extends AbstractScatterDiscovery {

    @Override
    public String discoveryMode() {
        return "auto-udp";
    }

    /**
     * 广播地址
     */
    private static final String BROADCAST_ADDR = "255.255.255.255";

    /**
     * 端口未配置告警（仅告警一次）
     */
    private final AtomicBoolean portWarned = new AtomicBoolean(false);

    /**
     * 构造方法，创建 Udp广播发现 实例。
     *
     * @param setting 方法入参 setting
     */
    public UdpBroadcastDiscovery(ScatterSetting setting) {
        super(setting);
    }

    @Override
    protected void doDiscoveryRound() {
        int port = setting.discoveryPort();
        if (port <= 0) {
            if (portWarned.compareAndSet(false, true)) {
                log.warn("UDP 自动发现要求固定端口（port>0），当前 port=0，跳过宣告");
            }
            return;
        }
        byte[] payload = announcePayloadBytes();
        ScatterFrame disc = new ScatterFrame(ScatterProtocol.TYPE_DISC,
                genRequestId(), setting.getServicePath(), payload);
        byte[] data = ScatterSyncHelper.sign(disc.encode());
        int burst = Math.max(1, setting.getAnnounceBurst());
        long gap = Math.max(0L, setting.getAnnounceBurstIntervalMillis());
        for (int round = 0; round < burst; round++) {
            if (round > 0 && gap > 0L) {
                try {
                    Thread.sleep(Math.min(gap, Math.max(0L, setting.getAutoDiscoveryIntervalMillis() / 2)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            announce(BROADCAST_ADDR, port, data, "广播");
            String group = setting.getMulticastGroup();
            if (StringUtils.isNotBlank(group)) {
                announce(group, port, data, "多播");
            }
        }
    }

    /**
     * DISC 宣告合并出新增成员后的回调：向新成员定向拉取完整服务表。
     *
     * <p>宣告默认只带自身条目（{@code announceMode=self}），所以「全表」必须在收到宣告后
     * 用单播 REQ 补拉：单播不受数据报大小限制，对端还会在回包前先合并本端自表，
     * 收敛仍是一来一回。回表目标取新增条目自身声明的 host:port（宣告方发送 DISC 用的是
     * 一次性临时端口，回源端口不可达）；优先选与收包源 IP 一致的条目（即宣告方本人）。</p>
     *
     * @param sender 收包源地址（可能为 null）
     * @param added  本次合并新增的成员条目（非空）
     */
    @Override
    protected void onNewMemberDiscovered(InetSocketAddress sender, List<Discovery> added) {
        if (CollectionUtils.isEmpty(added)) {
            return;
        }
        Discovery target = null;
        if (sender != null && sender.getAddress() != null) {
            String senderIp = sender.getAddress().getHostAddress();
            for (Discovery d : added) {
                if (d != null && senderIp.equals(d.getHost())) {
                    target = d;
                    break;
                }
            }
        }
        if (target == null) {
            target = added.get(0);
        }
        if (target == null || target.getHost() == null || target.getPort() <= 0
                || setting.getNodeId().equals(target.getServerId())) {
            return;
        }
        // 宣告默认只带自身条目（announceMode=self）：这里向宣告方定向拉取完整服务表，
        // 把「全表」从不可靠的 UDP 数据报搬到单播 REQ 上（成员数再多也不受 MTU 限制）。
        // 单播 REQ 与回表走同一帧通道，对端会先合并本端自表，收敛仍是一来一回。
        pullFullTable(target, sender);
    }

    /**
     * 向新增成员定向拉取完整服务表并合并（宣告只带自身时的补全步骤）。
     *
     * <p>失败只记 debug：对端会在它的下一轮宣告/心跳里再被拉到，不影响最终一致。</p>
     *
     * @param target 目标成员条目（用其 host:port，不用宣告源端口）
     * @param sender 收包源地址（仅日志用，可空）
     */
    private void pullFullTable(Discovery target, InetSocketAddress sender) {
        long timeout = Math.max(200L, Math.min(setting.getTimeoutMillis(), 3000L));
        ScatterContext ctx = new ScatterContext(String.valueOf(genRequestId()),
                setting.getServicePath(), timeout);
        ScatterNode node = new ScatterNode(target.getServerId(), target.getHost(),
                target.getPort(), setting.getProtocol(), getGroupId(), setting.getServicePath());
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                ScatterResult<List<Discovery>> result =
                        ScatterSyncHelper.fetch(ctx, node, timeout, fullTablePayloadBytes());
                if (result != null && result.isSuccess() && result.getData() != null) {
                    mergeRemote(result.getData());
                }
            } catch (Exception e) {
                log.debug("宣告后定向拉取全表失败: {}:{} ({}) - {}", node.getHost(), node.getPort(),
                        sender == null ? "-" : sender, e.getMessage());
            }
        }, FULL_TABLE_PULL_POOL);
    }

    /**
     * 定向拉取全表用的线程池：宣告处理在节点 server 的 worker 上，不能在里面同步等网络，
     * 否则一个慢对端会占住接收 worker。队列满直接丢弃（下一轮会再拉）。
     */
    private static final java.util.concurrent.ThreadPoolExecutor FULL_TABLE_PULL_POOL =
            new java.util.concurrent.ThreadPoolExecutor(2, 4, 10L, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(64),
                    r -> {
                        Thread t = new Thread(r, "scatter-udp-pull");
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());

    /**
     * 向目标地址发送一次 DISC 宣告（fire-and-forget，不等待响应）。
     *
     * <p>多播/广播出站网卡由路由表决定，而路由表在「多网卡、虚拟网卡、Tailscale/VPN」这类
     * 多宿主机上只会选中一块——单 socket 就是把整轮宣告押在某一块网卡上。这里按可用 IPv4
     * 网卡各建一个 socket 并显式 {@code setNetworkInterface} 指定出站网卡（{@code multicastPerInterface}），
     * 同时设置 TTL=1 把扩散限制在本地子网；多播组地址无效时退化为普通 UDP。</p>
     *
     * @param host 目标地址，不允许为 null
     * @param port 目标端口，不允许为 null
     * @param data 帧字节，不允许为 null
     * @param desc 日志描述（广播/多播）
     */
    private void announce(String host, int port, byte[] data, String desc) {
        boolean multicastTarget;
        try {
            multicastTarget = InetAddress.getByName(host).isMulticastAddress();
        } catch (Exception e) {
            log.debug("UDP 自动发现{}失败: 目标地址非法 {}:{} - {}", desc, host, port, e.getMessage());
            return;
        }
        List<NetworkInterface> interfaces = announceInterfaces();
        if (interfaces.isEmpty()) {
            sendOn(null, host, port, data, desc, multicastTarget);
            return;
        }
        int sent = 0;
        for (NetworkInterface nic : interfaces) {
            if (sendOn(nic, host, port, data, desc, multicastTarget)) {
                sent++;
            }
        }
        if (sent == 0) {
            log.debug("UDP 自动发现{}失败: 所有网卡均未发出 {}:{}", desc, host, port);
        }
    }

    /**
     * 宣告用的可用网卡列表（{@code multicastPerInterface=false} 或枚举失败时返回空，走单 socket 路径）。
     *
     * @return 网卡列表（可能为空）
     */
    private List<NetworkInterface> announceInterfaces() {
        if (!setting.isMulticastPerInterface()) {
            return List.of();
        }
        try {
            List<NetworkInterface> usable = new java.util.ArrayList<>();
            for (NetworkInterface nic : java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                if (!hasUsableIpv4(nic)) {
                    continue;
                }
                usable.add(nic);
            }
            return usable;
        } catch (Exception e) {
            log.debug("UDP 自动发现网卡枚举失败，退化为单 socket: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 网卡是否至少有一个可用的非回环 IPv4 地址（含 169.254 链路本地，多宿主机常靠它兜底）。
     *
     * @param nic 网卡
     * @return true 表示可用
     */
    private static boolean hasUsableIpv4(NetworkInterface nic) {
        for (InterfaceAddress ia : nic.getInterfaceAddresses()) {
            InetAddress addr = ia.getAddress();
            if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isAnyLocalAddress()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在指定网卡上发送一次宣告；{@code nic} 为 null 表示不绑定网卡（路由表决定）。
     *
     * @param nic             出站网卡（可空）
     * @param host            目标地址
     * @param port            目标端口
     * @param data            帧字节
     * @param desc            日志描述
     * @param multicastTarget 目标是否为多播地址
     * @return true 表示已发出
     */
    private boolean sendOn(NetworkInterface nic, String host, int port, byte[] data,
                           String desc, boolean multicastTarget) {
        DatagramSocket socket = null;
        try {
            InetAddress group = InetAddress.getByName(host);
            int ttl = setting.getMulticastTtl();
            if (multicastTarget) {
                MulticastSocket ms = new MulticastSocket(null);
                ms.setReuseAddress(true);
                ms.bind(new InetSocketAddress(0));
                ms.setBroadcast(true);
                if (ttl > 0) {
                    ms.setTimeToLive(ttl);
                }
                if (nic != null) {
                    ms.setNetworkInterface(nic);
                }
                socket = ms;
            } else {
                socket = new DatagramSocket();
                socket.setBroadcast(true);
            }
            socket.send(new DatagramPacket(data, data.length, new InetSocketAddress(group, port)));
            log.debug("UDP 自动发现{}完成: {}:{} via {}", desc, host, port,
                    nic == null ? "默认路由" : nic.getName());
            return true;
        } catch (Exception e) {
            log.debug("UDP 自动发现{}失败: {}:{} via {} - {}", desc, host, port,
                    nic == null ? "默认路由" : nic.getName(), e.getMessage());
            return false;
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                    // close 失败不影响发送结果
                }
            }
        }
    }
}
