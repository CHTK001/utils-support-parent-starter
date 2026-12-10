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

    /**
     * 判断 HTTP 响应状态行是否表示成功（2xx / 3xx）。
     *
     * <p>代理校验、连通性探测等场景都按「能拿到 2xx/3xx 响应」判为可达，
     * 统一在此实现，避免各处重复解析状态行。</p>
     *
     * @param statusLine 响应状态行，形如 {@code HTTP/1.1 200 OK}，允许为 null
     * @return true 表示成功
     */
    public static boolean isHttpSuccess(String statusLine) {
        if (statusLine == null || !statusLine.startsWith("HTTP/")) {
            return false;
        }
        int space = statusLine.indexOf(' ');
        if (space < 0 || space + 2 > statusLine.length()) {
            return false;
        }
        char first = statusLine.charAt(space + 1);
        return first == '2' || first == '3';
    }

    /**
     * 判断 HTTP 状态行是否为 200（隧道建立、严格成功口径）。
     *
     * @param statusLine 响应状态行，允许为 null
     * @return true 表示 200
     */
    public static boolean isHttpOk(String statusLine) {
        if (statusLine == null) {
            return false;
        }
        return statusLine.startsWith("HTTP/1.1 200") || statusLine.startsWith("HTTP/1.0 200");
    }

    /**
     * 从响应头文本中取状态行（第一行）。
     *
     * @param head 响应头文本，允许为 null
     * @return 状态行；无法取得时返回空串
     */
    public static String statusLineOf(String head) {
        if (head == null || head.isEmpty()) {
            return "";
        }
        int cr = head.indexOf('\r');
        return cr > 0 ? head.substring(0, cr) : head.trim();
    }

    /**
     * 解析 URL 的主机与端口（仅字符串解析，不发起请求）。
     *
     * <p>支持 {@code http://} 默认 80、{@code https://} 默认 443，以及显式端口；
     * 未写协议时按 {@code host[:port]} 处理。</p>
     *
     * @param url 目标地址
     * @return 长度为 2 的数组 {@code [host, port]}，无法解析时返回 null
     */
    public static String[] resolveHostAndPort(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String value = url.trim();
        boolean https = value.regionMatches(true, 0, "https://", 0, 8);
        boolean http = value.regionMatches(true, 0, "http://", 0, 7);
        String rest = value;
        if (https) {
            rest = value.substring(8);
        } else if (http) {
            rest = value.substring(7);
        }
        int slash = rest.indexOf('/');
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        if (authority.isEmpty()) {
            return null;
        }
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        int colon = authority.lastIndexOf(':');
        String host = colon > 0 ? authority.substring(0, colon) : authority;
        if (host.isEmpty()) {
            return null;
        }
        String port = colon > 0 ? authority.substring(colon + 1) : (https ? "443" : "80");
        return new String[]{host, port};
    }

    /**
     * 直连探测目标是否可达（不经代理），按能否拿到 2xx/3xx 响应判定。
     *
     * <p>用于区分「目标站本身不通」与「代理不可用」：目标本身不可达时，
     * 任何代理都会被判失败，此时应先修正探测地址而不是判定代理全部失效。</p>
     *
     * @param url           目标地址
     * @param timeoutMillis 超时（毫秒），{@code <= 0} 时用 5000
     * @return true 表示本机可直连到该目标
     */
    public static boolean isReachable(String url, int timeoutMillis) {
        String[] hostPort = resolveHostAndPort(url);
        if (hostPort == null) {
            return false;
        }
        int timeout = timeoutMillis > 0 ? timeoutMillis : 5000;
        int port;
        try {
            port = Integer.parseInt(hostPort[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress(hostPort[0], port), timeout);
            socket.setSoTimeout(timeout);
            String value = url.trim();
            String path = "/";
            int schemeEnd = value.indexOf("://");
            if (schemeEnd >= 0) {
                int slash = value.indexOf('/', schemeEnd + 3);
                if (slash >= 0) {
                    path = value.substring(slash);
                }
            }
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: " + hostPort[0]
                    + "\r\nConnection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            byte[] buf = new byte[32];
            int n = socket.getInputStream().read(buf);
            if (n <= 0) {
                return false;
            }
            return isHttpSuccess(statusLineOf(new String(buf, 0, n,
                    java.nio.charset.StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            return false;
        }
    }
}