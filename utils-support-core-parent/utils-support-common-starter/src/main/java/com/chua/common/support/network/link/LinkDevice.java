package com.chua.common.support.network.link;

import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 链路层网卡设备描述（通用对象）。
 *
 * <p>通过 JDK {@link NetworkInterface} 枚举本机网卡，提供原生链路层 socket 与帧构造
 * 所需的名称、索引、MAC 与 MTU 信息。</p>
 *
 * @param name        网卡名称（Linux 如 eth0，Windows 如以太网）
 * @param index       操作系统接口索引（Linux ifindex）
 * @param macAddress  硬件地址；没有 6 字节硬件地址时为 null
 * @param mtu         最大传输单元
 * @param loopback    是否回环
 * @param up          是否已启用
 * @param multicast   是否支持组播
 * @param pointToPoint 是否点对点
 * @param virtual     是否虚拟网卡
 * @author CH
 * @since 4.0.0.51
 */
public record LinkDevice(
        String name,
        int index,
        LinkAddress macAddress,
        int mtu,
        boolean loopback,
        boolean up,
        boolean multicast,
        boolean pointToPoint,
        boolean virtual) {

    /**
     * 枚举本机全部网卡（按名称排序）。
     *
     * @return 网卡列表；无网卡或枚举失败时返回空列表
     */
    public static List<LinkDevice> list() {
        List<LinkDevice> devices = new ArrayList<>();
        try {
            var iterator = NetworkInterface.networkInterfaces().iterator();
            while (iterator.hasNext()) {
                NetworkInterface nic = iterator.next();
                devices.add(fromNetworkInterface(nic));
            }
        } catch (SocketException | SecurityException e) {
            return List.of();
        }
        devices.sort(Comparator.comparing(LinkDevice::name));
        return List.copyOf(devices);
    }

    /**
     * 按名称查找网卡。
     *
     * @param name 网卡名称
     * @return 网卡；不存在返回 null
     */
    public static LinkDevice find(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String target = name.trim();
        for (LinkDevice device : list()) {
            if (device.name().equals(target)) {
                return device;
            }
        }
        return null;
    }

    /**
     * 获取 MAC；缺失时抛出可读异常。
     *
     * @return MAC 地址
     * @throws IllegalStateException 网卡没有 6 字节 MAC 时
     */
    public LinkAddress requireMacAddress() {
        if (macAddress == null) {
            throw new IllegalStateException("网卡没有可用的 MAC 地址: " + name);
        }
        return macAddress;
    }

    /**
     * 从 JDK 网卡对象映射。
     *
     * @param nic JDK 网卡
     * @return 链路层网卡对象
     */
    private static LinkDevice fromNetworkInterface(NetworkInterface nic) {
        byte[] hardware = null;
        try {
            hardware = nic.getHardwareAddress();
        } catch (SocketException ignored) {
            // 硬件地址不可读时保持 null
        }
        LinkAddress address = hardware != null && hardware.length == LinkAddress.LENGTH
                ? LinkAddress.of(hardware) : null;
        boolean up = false;
        boolean loopback = false;
        boolean multicast = false;
        boolean pointToPoint = false;
        int mtu = 0;
        try {
            up = nic.isUp();
        } catch (SocketException ignored) {
            // 保持 false
        }
        // isVirtual 不声明受检异常
        boolean virtual = nic.isVirtual();
        try {
            mtu = nic.getMTU();
            loopback = nic.isLoopback();
            multicast = nic.supportsMulticast();
            pointToPoint = nic.isPointToPoint();
        } catch (SocketException ignored) {
            // 保持默认值
        }
        return new LinkDevice(nic.getName(), nic.getIndex(), address, mtu,
                loopback, up, multicast, pointToPoint, virtual);
    }
}
