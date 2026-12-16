package com.chua.s7.support;

/**
 * S7 连接配置。
 *
 * <p>ISO-on-TCP（RFC1006，端口 102）连接参数：主机、端口、机架与槽位。
 * 槽位用于构造远端 TSAP（{@code 0x0100 | rack*32 | slot}），PLC 常见取值的
 * 机架 0 / 槽位 1（S7-300 的 CPU 槽）或槽位 2（S7-1200/1500 常为 1 或 2，按设备组态为准）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class S7Setting {

    /**
     * S7 缺省端口（ISO-on-TCP）
     */
    public static final int DEFAULT_PORT = 102;

    /**
     * 缺省机架
     */
    public static final int DEFAULT_RACK = 0;

    /**
     * 缺省槽位
     */
    public static final int DEFAULT_SLOT = 1;

    /**
     * 缺省连接/读超时（毫秒）
     */
    public static final int DEFAULT_TIMEOUT = 3_000;

    private String host = "127.0.0.1";

    private int port = DEFAULT_PORT;

    private int rack = DEFAULT_RACK;

    private int slot = DEFAULT_SLOT;

    private int timeout = DEFAULT_TIMEOUT;

    /**
     * 创建指定主机的配置。
     *
     * @param host 主机地址
     * @return 配置
     */
    public static S7Setting of(String host) {
        return new S7Setting().setHost(host);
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
    public S7Setting setHost(String host) {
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
    public S7Setting setPort(int port) {
        this.port = port;
        return this;
    }

    /**
     * 获取机架。
     *
     * @return 机架
     */
    public int getRack() {
        return rack;
    }

    /**
     * 设置机架。
     *
     * @param rack 机架（0~7）
     * @return 当前配置
     */
    public S7Setting setRack(int rack) {
        this.rack = rack;
        return this;
    }

    /**
     * 获取槽位。
     *
     * @return 槽位
     */
    public int getSlot() {
        return slot;
    }

    /**
     * 设置槽位。
     *
     * @param slot 槽位（0~31）
     * @return 当前配置
     */
    public S7Setting setSlot(int slot) {
        this.slot = slot;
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
     * 设置连接与读超时。
     *
     * @param timeout 超时（毫秒，必须 > 0）
     * @return 当前配置
     */
    public S7Setting setTimeout(int timeout) {
        this.timeout = timeout;
        return this;
    }

    /**
     * 计算远端 TSAP。
     *
     * @return 远端 TSAP（16 位）
     */
    public int remoteTsap() {
        return 0x0100 | ((rack & 0x07) << 5) | (slot & 0x1F);
    }

    /**
     * 校验配置。
     */
    public void validate() {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("S7 主机地址不能为空");
        }
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("S7 端口非法: " + port);
        }
        if (rack < 0 || rack > 7) {
            throw new IllegalArgumentException("S7 机架非法（0~7）: " + rack);
        }
        if (slot < 0 || slot > 31) {
            throw new IllegalArgumentException("S7 槽位非法（0~31）: " + slot);
        }
        if (timeout <= 0) {
            throw new IllegalArgumentException("S7 超时非法: " + timeout);
        }
    }
}
