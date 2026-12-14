package com.chua.rfid.support;

/**
 * RFID 读写器传输通道。
 *
 * <p>用于在 {@link RfidSetting} 中选择传输，并由
 * {@link RfidReader#create(RfidSetting)} 映射到对应的 SPI 实现。同一频段的
 * 编解码（{@link RfidCodec}）与传输通道正交：TCP 与串口共用同一套编解码。</p>
 *
 * <ul>
 *   <li>{@link #TCP}：网口读写器，默认端口见 {@link RfidSetting#DEFAULT_TCP_PORT}</li>
 *   <li>{@link #SERIAL}：串口读写器/模块（RS232/RS485）</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum RfidTransport {

    /**
     * TCP/IP 通道。
     */
    TCP("rfid-tcp", false),

    /**
     * 串口通道。
     */
    SERIAL("rfid-serial", true);

    /**
     * 对应的 SPI 扩展名。
     */
    private final String spiType;

    /**
     * 是否为串口通道。
     */
    private final boolean serial;

    /**
     * 构造传输枚举。
     *
     * @param spiType SPI 扩展名
     * @param serial  是否为串口
     */
    RfidTransport(String spiType, boolean serial) {
        this.spiType = spiType;
        this.serial = serial;
    }

    /**
     * 获取 SPI 扩展名。
     *
     * @return 扩展名
     */
    public String getSpiType() {
        return spiType;
    }

    /**
     * 是否为串口通道。
     *
     * @return 串口通道返回 {@code true}
     */
    public boolean isSerial() {
        return serial;
    }

    /**
     * 按名称解析传输方式（枚举名或 SPI 名，忽略大小写）。
     *
     * @param name 传输名，可为 null
     * @return 传输方式，未匹配返回 {@code null}
     */
    public static RfidTransport fromName(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        for (RfidTransport transport : values()) {
            if (transport.name().equalsIgnoreCase(trimmed)
                    || transport.spiType.equalsIgnoreCase(trimmed)) {
                return transport;
            }
        }
        return null;
    }
}
