package com.chua.rfid.support.client;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.RfidSetting;
import com.fazecast.jSerialComm.SerialPort;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * RFID 串口通道：RS232/RS485 读写器模块的行协议交换（jSerialComm）。
 *
 * <p>与 TCP 共用同一套行编解码与 {@code END} 行界定；串口无连接语义，
 * 响应以读超时窗口内的静默间隙收尾（连续无新字节即视为一帧完整）。</p>
 *
 * <p>SPI 别名：{@code rfid-serial}、{@code serial}、{@code rs485}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"rfid-serial", "serial", "rs485"})
public class RfidSerialClient extends AbstractRfidClient {

    /**
     * 响应帧最大字节（防止对端持续灌数打爆内存）。
     */
    public static final int MAX_FRAME_BYTES = 1 << 20;

    /**
     * 静默间隙判帧（毫秒）：串口无帧界定，连续无新字节即收尾。
     */
    public static final int QUIET_MILLIS = 120;

    private volatile SerialPort port;

    /**
     * 创建使用默认配置的客户端。
     */
    public RfidSerialClient() {
        super();
    }

    /**
     * 创建客户端。
     *
     * @param setting 配置
     */
    public RfidSerialClient(RfidSetting setting) {
        super(setting);
    }

    @Override
    protected String describeEndpoint() {
        RfidSetting setting = getSetting();
        return "rfid-serial://" + setting.getPortName() + "@" + setting.getBaudRate();
    }

    @Override
    protected void openChannel() {
        RfidSetting setting = getSetting();
        SerialPort opened = SerialPort.getCommPort(setting.getPortName());
        opened.setBaudRate(setting.getBaudRate());
        opened.setNumDataBits(setting.getDataBits());
        opened.setNumStopBits(toStopBits(setting.getStopBits()));
        opened.setParity(toParity(setting.getParity()));
        opened.setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, setting.getReadTimeout(), 0);
        if (!opened.openPort()) {
            throw new RfidException("RFID 串口打开失败: " + describeEndpoint());
        }
        port = opened;
    }

    @Override
    protected byte[] exchange(byte[] frame) {
        SerialPort current = port;
        if (current == null || !current.isOpen()) {
            throw new RfidException("RFID 串口未打开: " + describeEndpoint());
        }
        int written = current.writeBytes(frame, frame.length);
        if (written < 0) {
            throw new RfidException("RFID 串口发送失败: " + describeEndpoint());
        }
        return readQuietly(current);
    }

    @Override
    protected void closeChannel() {
        SerialPort current = port;
        port = null;
        if (current != null && current.isOpen()) {
            current.closePort();
        }
    }

    /**
     * 静默间隙收帧：读到 END 行或连续 {@link #QUIET_MILLIS} 无新字节即返回。
     *
     * @param target 串口
     * @return 响应帧字节
     */
    static byte[] readQuietly(SerialPort target) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        long deadline = System.currentTimeMillis() + Math.max(1_000, readTimeoutOf(target));
        long lastDataAt = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            int available = target.bytesAvailable();
            if (available > 0) {
                int read = target.readBytes(chunk, Math.min(chunk.length, Math.max(available, 1)));
                if (read > 0) {
                    buffer.write(chunk, 0, read);
                    lastDataAt = System.currentTimeMillis();
                    if (buffer.size() > MAX_FRAME_BYTES) {
                        throw new RfidException("RFID 串口响应帧超限: " + MAX_FRAME_BYTES + " 字节");
                    }
                    String text = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
                    if (RfidTcpClient.hasEndLine(text)) {
                        return buffer.toByteArray();
                    }
                }
            } else if (buffer.size() > 0 && System.currentTimeMillis() - lastDataAt >= QUIET_MILLIS) {
                return buffer.toByteArray();
            } else {
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RfidException("RFID 串口读取被中断", e);
                }
            }
        }
        if (buffer.size() == 0) {
            throw new RfidException("RFID 串口响应超时（无数据）");
        }
        return buffer.toByteArray();
    }

    private static int readTimeoutOf(SerialPort target) {
        // jSerialComm 不回读超时配置，按调用方在 openChannel 设定的读超时同口径取兜底
        return 3_000;
    }

    private static int toStopBits(int configured) {
        return configured == RfidSetting.STOP_BITS_TWO
                ? SerialPort.TWO_STOP_BITS : SerialPort.ONE_STOP_BIT;
    }

    private static int toParity(int configured) {
        return switch (configured) {
            case RfidSetting.PARITY_ODD -> SerialPort.ODD_PARITY;
            case RfidSetting.PARITY_EVEN -> SerialPort.EVEN_PARITY;
            default -> SerialPort.NO_PARITY;
        };
    }
}
