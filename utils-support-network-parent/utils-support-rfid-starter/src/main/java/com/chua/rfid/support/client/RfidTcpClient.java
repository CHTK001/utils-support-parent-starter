package com.chua.rfid.support.client;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.RfidSetting;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * RFID TCP 通道：网口读写器单连接行协议交换。
 *
 * <p>一次命令一次响应：发送请求帧后按行读到 {@code END} 行（或连接关闭）为止，
 * 避免把下一条命令的响应误读进本轮。读写超时各取配置值。</p>
 *
 * <p>SPI 别名：{@code rfid-tcp}、{@code tcp}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"rfid-tcp", "tcp"})
public class RfidTcpClient extends AbstractRfidClient {

    /**
     * 响应帧最大字节（防止对端持续灌数打爆内存）。
     */
    public static final int MAX_FRAME_BYTES = 1 << 20;

    private volatile Socket socket;

    /**
     * 创建使用默认配置的客户端。
     */
    public RfidTcpClient() {
        super();
    }

    /**
     * 创建客户端。
     *
     * @param setting 配置
     */
    public RfidTcpClient(RfidSetting setting) {
        super(setting);
    }

    @Override
    protected String describeEndpoint() {
        return "rfid-tcp://" + getSetting().getHost() + ":" + getSetting().getPort();
    }

    @Override
    protected void openChannel() {
        RfidSetting setting = getSetting();
        Socket created = new Socket();
        try {
            created.connect(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.getConnectTimeout());
            created.setSoTimeout(setting.getReadTimeout());
            created.setTcpNoDelay(true);
            socket = created;
        } catch (IOException e) {
            closeQuietly(created);
            socket = null;
            throw new RfidException("RFID TCP 连接失败: " + describeEndpoint() + " - " + e.getMessage(), e);
        }
    }

    @Override
    protected byte[] exchange(byte[] frame) {
        Socket current = socket;
        if (current == null || current.isClosed()) {
            throw new RfidException("RFID TCP 通道未打开: " + describeEndpoint());
        }
        RfidSetting setting = getSetting();
        try {
            current.setSoTimeout(setting.getReadTimeout());
            java.io.OutputStream out = current.getOutputStream();
            out.write(frame);
            out.flush();
            return readUntilEnd(current.getInputStream());
        } catch (IOException e) {
            throw new RfidException("RFID TCP 交换失败: " + describeEndpoint() + " - " + e.getMessage(), e);
        }
    }

    @Override
    protected void closeChannel() {
        Socket current = socket;
        socket = null;
        closeQuietly(current);
    }

    /**
     * 读到 {@code END} 行为止的一组响应行（含行尾换行拼回）。
     *
     * @param in 输入流
     * @return 响应帧字节
     * @throws IOException 读失败
     */
    static byte[] readUntilEnd(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        StringBuilder tail = new StringBuilder();
        int read;
        while ((read = in.read(chunk)) >= 0) {
            buffer.write(chunk, 0, read);
            if (buffer.size() > MAX_FRAME_BYTES) {
                throw new IOException("RFID 响应帧超限: " + MAX_FRAME_BYTES + " 字节");
            }
            String text = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            if (hasEndLine(text)) {
                return buffer.toByteArray();
            }
            tail.setLength(0);
            tail.append(text);
        }
        return buffer.toByteArray();
    }

    /**
     * 判断响应文本是否含完整的 {@code END} 行。
     *
     * @param text 响应文本
     * @return 含 END 行返回 {@code true}
     */
    static boolean hasEndLine(String text) {
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("END")) {
                return true;
            }
        }
        return false;
    }

    private static void closeQuietly(Socket target) {
        if (target != null) {
            try {
                target.close();
            } catch (IOException ignored) {
                // 关闭失败只影响回收，不打断主流程
            }
        }
    }
}
