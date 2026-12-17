package com.chua.bacnet.support;

/**
 * BACnet/IP 连接与对象点位配置。
 *
 * <p>BACnet/IP 使用 UDP 47808（0xBAC0）。单播读属性只需要对端设备地址；
 * 设备发现（Who-Is）是广播，本模块把它单独做成客户端方法，不在轮询前强制发现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class BacnetSetting {

    /**
     * BACnet/IP 缺省端口（0xBAC0 = 47808）
     */
    public static final int DEFAULT_PORT = 47808;

    /**
     * 缺省超时（毫秒）
     */
    public static final int DEFAULT_TIMEOUT = 3_000;

    private String host = "127.0.0.1";

    private int port = DEFAULT_PORT;

    private int timeout = DEFAULT_TIMEOUT;

    /**
     * 本端绑定端口：0 表示由系统分配（只做单播读/写时不需要固定端口）。
     */
    private int localPort = 0;

    /**
     * 创建指定设备的配置。
     *
     * @param host 设备地址
     * @return 配置
     */
    public static BacnetSetting of(String host) {
        return new BacnetSetting().setHost(host);
    }

    /**
     * 获取设备地址。
     *
     * @return 主机
     */
    public String getHost() {
        return host;
    }

    /**
     * 设置设备地址。
     *
     * @param host 主机
     * @return 当前配置
     */
    public BacnetSetting setHost(String host) {
        this.host = host;
        return this;
    }

    /**
     * 获取设备端口。
     *
     * @return 端口
     */
    public int getPort() {
        return port;
    }

    /**
     * 设置设备端口。
     *
     * @param port 端口
     * @return 当前配置
     */
    public BacnetSetting setPort(int port) {
        this.port = port;
        return this;
    }

    /**
     * 获取读超时。
     *
     * @return 超时（毫秒）
     */
    public int getTimeout() {
        return timeout;
    }

    /**
     * 设置读超时。
     *
     * @param timeout 超时（毫秒，必须 > 0）
     * @return 当前配置
     */
    public BacnetSetting setTimeout(int timeout) {
        this.timeout = timeout;
        return this;
    }

    /**
     * 获取本端绑定端口。
     *
     * @return 本端端口（0=系统分配）
     */
    public int getLocalPort() {
        return localPort;
    }

    /**
     * 设置本端绑定端口。
     *
     * @param localPort 本端端口（0=系统分配）
     * @return 当前配置
     */
    public BacnetSetting setLocalPort(int localPort) {
        this.localPort = localPort;
        return this;
    }

    /**
     * 校验配置。
     */
    public void validate() {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("BACnet 设备地址不能为空");
        }
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("BACnet 端口非法: " + port);
        }
        if (localPort < 0 || localPort > 65535) {
            throw new IllegalArgumentException("BACnet 本端端口非法: " + localPort);
        }
        if (timeout <= 0) {
            throw new IllegalArgumentException("BACnet 超时非法: " + timeout);
        }
    }
}
