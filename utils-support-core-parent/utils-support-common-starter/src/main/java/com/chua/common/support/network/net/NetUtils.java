package com.chua.common.support.network.net;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.List;

/**
 * 网络工具类
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public final class NetUtils {

    /**
     * Local_host_cache
     */
    private static final String LOCAL_HOST_CACHE;
    /**
     * Any_host
     */
    private static final String ANY_HOST = "0.0.0.0";
    /**
     * Localhost
     */
    private static final String LOCALHOST = "127.0.0.1";
    /**
     * Localhost_ipv6
     */
    private static final String LOCALHOST_IPV6 = "0:0:0:0:0:0:0:1";

    static {
        String host = resolveLocalHost();
        LOCAL_HOST_CACHE = host;
    }

    /**
     * 创建 NetUtils 实例
     */
    private NetUtils() {
    }

    /**
     * 获取本地主机地址
     *
     * @return 本地主机地址
     */
    public static String getLocalHost() {
        return LOCAL_HOST_CACHE;
    }

    /**
     * 获取公网地址
     *
     * @return 公网地址，获取失败时返回本地地址
     */
    public static String getPublicAddress() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (networkInterface.isLoopback() || networkInterface.isVirtual() || !networkInterface.isUp()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = networkInterface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        String hostAddress = address.getHostAddress();
                        if (!hostAddress.startsWith("10.") && !hostAddress.startsWith("172.")
                                && !hostAddress.startsWith("192.168.") && !hostAddress.startsWith("127.")) {
                            return hostAddress;
                        }
                    }
                }
            }
        } catch (SocketException e) {
            // ignore
        }
        return getLocalHost();
    }

    /**
     * 判断是否为本地地址
     *
     * @param host 主机地址
     * @return 是否本地地址
     */
    public static boolean isLocalHost(String host) {
        if (StringUtils.isEmpty(host)) {
            return false;
        }
        return LOCALHOST.equals(host)
                || LOCALHOST_IPV6.equals(host)
                || "localhost".equalsIgnoreCase(host)
                || "localhost.localdomain".equalsIgnoreCase(host);
    }

    /**
     * 判断地址是否指向本机（回环、通配，或本机任一已启用网卡上分配的地址）。
     *
     * <p>主机台账与 Docker 主机上下文共用本方法，不要各自再写一套网卡枚举。</p>
     *
     * @param address 主机地址（域名或 IP）
     * @return 是否本机地址
     */
    public static boolean isLocalAddress(String address) {
        if (StringUtils.isEmpty(address)) {
            return false;
        }
        try {
            InetAddress target = InetAddress.getByName(address.trim());
            if (target.isLoopbackAddress() || target.isAnyLocalAddress()) {
                return true;
            }
            for (Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces(); nics.hasMoreElements(); ) {
                NetworkInterface nic = nics.nextElement();
                if (!nic.isUp()) {
                    continue;
                }
                for (InterfaceAddress assigned : nic.getInterfaceAddresses()) {
                    if (assigned.getAddress().equals(target)) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[net] 本机地址判定失败 {}: {}", address, e.getMessage());
        }
        return false;
    }

    /**
     * 判断是否为任意地址
     *
     * @param host 主机地址
     * @return 是否任意地址
     */
    public static boolean isAnyHost(String host) {
        return ANY_HOST.equals(host) || "0.0.0.0".equals(host);
    }

    /**
     * 枚举本机全部网卡 IPv4（非回环——多网卡全部返回，供白名单等"命中其一"场景）。
     *
     * @return 本机全部 IPv4 列表（可能为空）
     */
    public static List<String> getLocalIps() {
        List<String> ips = Wraps.list();
        try {
            Enumeration<NetworkInterface> nifs = NetworkInterface.getNetworkInterfaces();
            while (nifs.hasMoreElements()) {
                NetworkInterface nif = nifs.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = nif.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        String ip = address.getHostAddress();
                        if (ip != null && !ips.contains(ip)) {
                            ips.add(ip);
                        }
                    }
                }
            }
        } catch (SocketException ignored) {
            // 网卡枚举失败——返回空列表
        }
        return ips;
    }

    /**
     * 获取「本机对外首选 IPv4」。
     *
     * <p>与 {@link #getLocalHost()} 的区别：后者只是 {@code InetAddress.getLocalHost()} 的结果，
     * 在多网卡 / 回环优先的机器上可能拿到 {@code 127.0.0.1}，而本方法会跳过回环网卡，
     * 取第一张可用网卡的 IPv4 —— 这才是「别的机器访问本机」应该填的地址。
     * 典型用途：把连接串里的 {@code 127.0.0.1} 替换为真实地址后再转给远端的
     * guacd / websockify 之类代理进程。</p>
     *
     * @return 非回环 IPv4；无可用网卡时退回 {@link #getLocalHost()}，再退回 {@code 127.0.0.1}
     */
    public static String getPreferredLocalIp() {
        List<String> ips = getLocalIps();
        if (!ips.isEmpty()) {
            return ips.getFirst();
        }
        String localHost = getLocalHost();
        if (StringUtils.isNotBlank(localHost) && !isLocalHost(localHost)) {
            return localHost;
        }
        return LOCALHOST;
    }

    /**
     * IPv4 地址转 long（用于区间比较）。
     *
     * @param ip IPv4 地址（如 192.168.1.5）
     * @return 数值（非法输入抛出异常）
     */
    public static long ipToLong(String ip) {
        String[] parts = ip.split("\\.");
        long value = 0;
        for (int i = 0; i < 4; i++) {
            value = (value << 8) | (Integer.parseInt(parts[i]) & 0xFF);
        }
        return value;
    }

    /**
     * 判断 IP 是否在 [start, end] 区间内（IPv4）。
     *
     * @param ip    待判断 IP
     * @param start 区间起点
     * @param end   区间终点
     * @return 是否在区间内（非法输入返回 false）
     */
    public static boolean ipInRange(String ip, String start, String end) {
        try {
            long value = ipToLong(ip);
            return ipToLong(start) <= value && value <= ipToLong(end);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 判断本机指定端口是否已被占用。
     *
     * <p>实现方式：尝试与 {@code localhost:port} 建立一次 TCP 连接，
     * 连接成功说明有进程在该端口监听；连接失败（拒绝/超时/无权限）视为未被占用。
     * 仅用于本机端口占用探测，不适用于探测远端主机端口——远端主机不可达同样会
     * 返回 {@code false}，语义上是"未探测到监听"而非"确认空闲"。</p>
     *
     * @param port 待探测端口，合法范围为 1~65535
     * @return 本机该端口已被占用返回 true，否则返回 false
     */
    public static boolean isPortInUsed(int port) {
        if (port <= 0 || port > 65535) {
            return false;
        }
        try (Socket socket = new Socket(LOCALHOST, port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 解析LocalHost
     * @return 结果字符串
     */
    private static String resolveLocalHost() {
        try {
            InetAddress localHost = InetAddress.getLocalHost();
            if (localHost != null) {
                return localHost.getHostAddress();
            }
        } catch (Exception e) {
            log.debug("[net] 本机地址解析失败，回退 127.0.0.1: {}", e.getMessage());
        }
        return LOCALHOST;
    }
}