package com.chua.dnp3.support;

/**
 * DNP3 主站连接配置。
 *
 * <p>只支持 TCP 链路（DNP3 over TCP，缺省端口 20000）；串口（RTU）与 TLS 不在本模块范围。
 * 地址是 DNP3 链路地址：主站地址与从站（outstation）地址必须与设备侧一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class Dnp3Setting {

    /**
     * 缺省 DNP3 TCP 端口
     */
    public static final int DEFAULT_PORT = 20000;

    /**
     * 缺省主站地址
     */
    public static final int DEFAULT_MASTER_ADDRESS = 1;

    /**
     * 缺省从站地址
     */
    public static final int DEFAULT_OUTSTATION_ADDRESS = 10;

    /**
     * 缺省超时（毫秒）
     */
    public static final int DEFAULT_TIMEOUT = 5_000;

    private String host = "127.0.0.1";

    private int port = DEFAULT_PORT;

    private int masterAddress = DEFAULT_MASTER_ADDRESS;

    private int outstationAddress = DEFAULT_OUTSTATION_ADDRESS;

    private int timeout = DEFAULT_TIMEOUT;

    /**
     * 创建指向指定主机的配置。
     *
     * @param host 主机名或 IP
     * @return 配置
     */
    public static Dnp3Setting of(String host) {
        return new Dnp3Setting().setHost(host);
    }

    /**
     * 获取主机。
     *
     * @return 主机
     */
    public String getHost() {
        return host;
    }

    /**
     * 设置主机。
     *
     * @param host 主机
     * @return 当前配置
     */
    public Dnp3Setting setHost(String host) {
        this.host = host;
        return this;
    }

    /**
     * 获取端口。
     *
     * @return 端口
     */
    public int getPort() {
        return port;
    }

    /**
     * 设置端口。
     *
     * @param port 端口
     * @return 当前配置
     */
    public Dnp3Setting setPort(int port) {
        this.port = port;
        return this;
    }

    /**
     * 获取主站地址。
     *
     * @return 主站链路地址
     */
    public int getMasterAddress() {
        return masterAddress;
    }

    /**
     * 设置主站地址。
     *
     * @param masterAddress 主站链路地址（0~65519）
     * @return 当前配置
     */
    public Dnp3Setting setMasterAddress(int masterAddress) {
        this.masterAddress = masterAddress;
        return this;
    }

    /**
     * 获取从站地址。
     *
     * @return 从站链路地址
     */
    public int getOutstationAddress() {
        return outstationAddress;
    }

    /**
     * 设置从站地址。
     *
     * @param outstationAddress 从站链路地址（0~65519）
     * @return 当前配置
     */
    public Dnp3Setting setOutstationAddress(int outstationAddress) {
        this.outstationAddress = outstationAddress;
        return this;
    }

    /**
     * 获取超时。
     *
     * @return 超时（毫秒）
     */
    public int getTimeout() {
        return timeout;
    }

    /**
     * 设置超时。
     *
     * @param timeout 超时（毫秒，必须 > 0）
     * @return 当前配置
     */
    public Dnp3Setting setTimeout(int timeout) {
        this.timeout = timeout;
        return this;
    }

    /**
     * 端点文本（{@code host:port}），给 DNP3 {@code EndpointList} 使用。
     *
     * @return 端点
     */
    public String endpoint() {
        return host + ":" + port;
    }

    /**
     * 校验配置。
     */
    public void validate() {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("DNP3 缺少 host");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("DNP3 端口非法: " + port);
        }
        if (masterAddress < 0 || masterAddress > 65519) {
            throw new IllegalArgumentException("DNP3 主站地址非法: " + masterAddress);
        }
        if (outstationAddress < 0 || outstationAddress > 65519) {
            throw new IllegalArgumentException("DNP3 从站地址非法: " + outstationAddress);
        }
        if (timeout <= 0) {
            throw new IllegalArgumentException("DNP3 超时非法: " + timeout);
        }
    }
}
