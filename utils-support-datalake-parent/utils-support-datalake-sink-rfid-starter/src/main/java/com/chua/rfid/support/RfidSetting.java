package com.chua.rfid.support;

/**
 * RFID 读写器连接配置。
 *
 * <p>同一个配置对象同时描述 TCP 与串口两种传输，由 {@link #getTransport()} 选择：</p>
 * <ul>
 *   <li>TCP：{@link #getHost()}、{@link #getPort()}</li>
 *   <li>串口：{@link #getPortName()}、波特率、数据位、停止位、校验位</li>
 *   <li>公共：频段、读功率、天线掩码、超时与重试</li>
 * </ul>
 *
 * <p>所有 setter 返回 {@code this}，便于链式配置：</p>
 * <pre>{@code
 * RfidSetting tcp = RfidSetting.of("192.168.1.10", 4001).setBand(RfidBand.UHF_EPC_GEN2);
 * RfidSetting serial = RfidSetting.ofSerial("COM3").setBaudRate(115200);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class RfidSetting {

    /**
     * 默认 TCP 端口（通用文本协议占位口，真实设备以厂商口径为准）。
     */
    public static final int DEFAULT_TCP_PORT = 4001;

    /**
     * 默认频段。
     */
    public static final RfidBand DEFAULT_BAND = RfidBand.UHF_EPC_GEN2;

    /**
     * 默认连接超时（毫秒）。
     */
    public static final int DEFAULT_CONNECT_TIMEOUT = 5_000;

    /**
     * 默认读超时（毫秒）。
     */
    public static final int DEFAULT_READ_TIMEOUT = 3_000;

    /**
     * 默认读功率原值（厂商口径 dBm×100 或步进值，由编解码解释；0 表示不下发）。
     */
    public static final int DEFAULT_POWER = 0;

    /**
     * 默认主机地址。
     */
    public static final String DEFAULT_HOST = "127.0.0.1";

    /**
     * 默认波特率。
     */
    public static final int DEFAULT_BAUD_RATE = 115_200;

    /**
     * 默认数据位。
     */
    public static final int DEFAULT_DATA_BITS = 8;

    /**
     * 校验位：无。
     */
    public static final int PARITY_NONE = 0;

    /**
     * 校验位：奇校验。
     */
    public static final int PARITY_ODD = 1;

    /**
     * 校验位：偶校验。
     */
    public static final int PARITY_EVEN = 2;

    /**
     * 停止位：1。
     */
    public static final int STOP_BITS_ONE = 1;

    /**
     * 停止位：2。
     */
    public static final int STOP_BITS_TWO = 2;

    /**
     * 端口上限。
     */
    private static final int MAX_PORT = 0xFFFF;

    /**
     * 主机地址（TCP）。
     */
    private String host = DEFAULT_HOST;

    /**
     * 传输方式。
     */
    private RfidTransport transport = RfidTransport.TCP;

    /**
     * 端口（TCP）。
     */
    private int port = DEFAULT_TCP_PORT;

    /**
     * 频段。
     */
    private RfidBand band = DEFAULT_BAND;

    /**
     * 读功率原值（0 表示不下发，交设备默认）。
     */
    private int power = DEFAULT_POWER;

    /**
     * 天线掩码（位图，0 表示全天线，交编解码解释）。
     */
    private int antennaMask;

    /**
     * 连接超时（毫秒）。
     */
    private int connectTimeout = DEFAULT_CONNECT_TIMEOUT;

    /**
     * 读超时（毫秒）。
     */
    private int readTimeout = DEFAULT_READ_TIMEOUT;

    /**
     * 请求失败后的重试次数（不含首次请求）。
     */
    private int retries;

    /**
     * 串口名称，如 {@code COM3} 或 {@code /dev/ttyUSB0}。
     */
    private String portName;

    /**
     * 波特率。
     */
    private int baudRate = DEFAULT_BAUD_RATE;

    /**
     * 数据位。
     */
    private int dataBits = DEFAULT_DATA_BITS;

    /**
     * 停止位。
     */
    private int stopBits = STOP_BITS_ONE;

    /**
     * 校验位。
     */
    private int parity = PARITY_NONE;

    /**
     * 创建一份独立的默认配置。
     *
     * @return 默认配置
     */
    public static RfidSetting defaults() {
        return new RfidSetting();
    }

    /**
     * 创建指定 TCP 地址的配置。
     *
     * @param host 主机地址
     * @param port 端口
     * @return 配置实例
     */
    public static RfidSetting of(String host, int port) {
        return new RfidSetting().setHost(host).setPort(port);
    }

    /**
     * 创建指定串口的配置。
     *
     * @param portName 串口名称
     * @return 配置实例
     */
    public static RfidSetting ofSerial(String portName) {
        return new RfidSetting().setPortName(portName).setTransport(RfidTransport.SERIAL);
    }

    /**
     * 获取主机地址。
     *
     * @return 主机地址
     */
    public String getHost() {
        return host;
    }

    /**
     * 设置主机地址。
     *
     * @param host 主机地址
     * @return 当前配置
     */
    public RfidSetting setHost(String host) {
        this.host = host;
        return this;
    }

    /**
     * 获取传输方式。
     *
     * @return 传输方式
     */
    public RfidTransport getTransport() {
        return transport;
    }

    /**
     * 设置传输方式。
     *
     * @param transport 传输方式
     * @return 当前配置
     */
    public RfidSetting setTransport(RfidTransport transport) {
        if (transport == null) {
            throw new IllegalArgumentException("RFID 传输方式不能为空");
        }
        this.transport = transport;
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
    public RfidSetting setPort(int port) {
        this.port = port;
        return this;
    }

    /**
     * 获取频段。
     *
     * @return 频段
     */
    public RfidBand getBand() {
        return band;
    }

    /**
     * 设置频段。
     *
     * @param band 频段
     * @return 当前配置
     */
    public RfidSetting setBand(RfidBand band) {
        if (band == null) {
            throw new IllegalArgumentException("RFID 频段不能为空");
        }
        this.band = band;
        return this;
    }

    /**
     * 按名称设置频段（无法识别的名称抛出可读异常）。
     *
     * @param name 频段名
     * @return 当前配置
     */
    public RfidSetting setBandName(String name) {
        RfidBand parsed = RfidBand.fromName(name);
        if (parsed == null) {
            throw new IllegalArgumentException("RFID 频段名非法: " + name);
        }
        this.band = parsed;
        return this;
    }

    /**
     * 获取读功率原值。
     *
     * @return 功率原值
     */
    public int getPower() {
        return power;
    }

    /**
     * 设置读功率原值（0 表示不下发）。
     *
     * @param power 功率原值
     * @return 当前配置
     */
    public RfidSetting setPower(int power) {
        this.power = power;
        return this;
    }

    /**
     * 获取天线掩码。
     *
     * @return 天线掩码
     */
    public int getAntennaMask() {
        return antennaMask;
    }

    /**
     * 设置天线掩码。
     *
     * @param antennaMask 天线掩码
     * @return 当前配置
     */
    public RfidSetting setAntennaMask(int antennaMask) {
        this.antennaMask = antennaMask;
        return this;
    }

    /**
     * 获取连接超时。
     *
     * @return 连接超时（毫秒）
     */
    public int getConnectTimeout() {
        return connectTimeout;
    }

    /**
     * 设置连接超时。
     *
     * @param connectTimeout 连接超时（毫秒）
     * @return 当前配置
     */
    public RfidSetting setConnectTimeout(int connectTimeout) {
        this.connectTimeout = connectTimeout;
        return this;
    }

    /**
     * 获取读超时。
     *
     * @return 读超时（毫秒）
     */
    public int getReadTimeout() {
        return readTimeout;
    }

    /**
     * 设置读超时。
     *
     * @param readTimeout 读超时（毫秒）
     * @return 当前配置
     */
    public RfidSetting setReadTimeout(int readTimeout) {
        this.readTimeout = readTimeout;
        return this;
    }

    /**
     * 获取重试次数。
     *
     * @return 重试次数
     */
    public int getRetries() {
        return retries;
    }

    /**
     * 设置重试次数（负数按 0 处理）。
     *
     * @param retries 重试次数
     * @return 当前配置
     */
    public RfidSetting setRetries(int retries) {
        this.retries = Math.max(0, retries);
        return this;
    }

    /**
     * 获取串口名称。
     *
     * @return 串口名称
     */
    public String getPortName() {
        return portName;
    }

    /**
     * 设置串口名称。
     *
     * @param portName 串口名称，如 {@code COM3}、{@code /dev/ttyUSB0}
     * @return 当前配置
     */
    public RfidSetting setPortName(String portName) {
        this.portName = portName;
        return this;
    }

    /**
     * 获取波特率。
     *
     * @return 波特率
     */
    public int getBaudRate() {
        return baudRate;
    }

    /**
     * 设置波特率。
     *
     * @param baudRate 波特率
     * @return 当前配置
     */
    public RfidSetting setBaudRate(int baudRate) {
        this.baudRate = baudRate;
        return this;
    }

    /**
     * 获取数据位。
     *
     * @return 数据位
     */
    public int getDataBits() {
        return dataBits;
    }

    /**
     * 设置数据位。
     *
     * @param dataBits 数据位，5~8
     * @return 当前配置
     */
    public RfidSetting setDataBits(int dataBits) {
        this.dataBits = dataBits;
        return this;
    }

    /**
     * 获取停止位。
     *
     * @return 停止位
     */
    public int getStopBits() {
        return stopBits;
    }

    /**
     * 设置停止位。
     *
     * @param stopBits 停止位
     * @return 当前配置
     */
    public RfidSetting setStopBits(int stopBits) {
        this.stopBits = stopBits;
        return this;
    }

    /**
     * 获取校验位。
     *
     * @return 校验位
     */
    public int getParity() {
        return parity;
    }

    /**
     * 设置校验位。
     *
     * @param parity 校验位
     * @return 当前配置
     */
    public RfidSetting setParity(int parity) {
        this.parity = parity;
        return this;
    }

    /**
     * 按当前传输方式校验配置。
     *
     * @throws RfidException 配置非法时抛出
     */
    public void validate() {
        if (transport == null) {
            throw new RfidException("RFID 传输方式不能为空");
        }
        if (band == null) {
            throw new RfidException("RFID 频段不能为空");
        }
        if (connectTimeout <= 0) {
            throw new RfidException("RFID 连接超时非法: " + connectTimeout);
        }
        if (readTimeout <= 0) {
            throw new RfidException("RFID 读超时非法: " + readTimeout);
        }
        if (transport.isSerial()) {
            validateSerial();
        } else {
            validateNetwork();
        }
    }

    /**
     * 校验网络（TCP）配置。
     *
     * @throws RfidException 配置非法时抛出
     */
    public void validateNetwork() {
        if (host == null || host.isBlank()) {
            throw new RfidException("RFID 主机地址不能为空");
        }
        if (port <= 0 || port > MAX_PORT) {
            throw new RfidException("RFID 端口非法: " + port);
        }
    }

    /**
     * 校验串口配置。
     *
     * @throws RfidException 配置非法时抛出
     */
    public void validateSerial() {
        if (portName == null || portName.isBlank()) {
            throw new RfidException("RFID 串口名称不能为空");
        }
        if (baudRate <= 0) {
            throw new RfidException("RFID 波特率非法: " + baudRate);
        }
        if (dataBits < 5 || dataBits > 8) {
            throw new RfidException("RFID 数据位非法: " + dataBits);
        }
        if (stopBits != STOP_BITS_ONE && stopBits != STOP_BITS_TWO) {
            throw new RfidException("RFID 停止位非法: " + stopBits);
        }
        if (parity != PARITY_NONE && parity != PARITY_ODD && parity != PARITY_EVEN) {
            throw new RfidException("RFID 校验位非法: " + parity);
        }
    }
}
