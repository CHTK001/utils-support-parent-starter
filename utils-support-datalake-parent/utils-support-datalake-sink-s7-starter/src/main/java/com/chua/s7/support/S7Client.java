package com.chua.s7.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * S7 客户端：自带 ISO-on-TCP（RFC1006）与 S7comm 报文编解码，不依赖第三方 S7 库。
 *
 * <p>一次会话的报文顺序：COTP 连接请求（CR）→ 连接确认（CC）→
 * Setup Communication（协商 PDU 长度与并行任务数）→ 若干 Read Var。
 * 本实现只做「读」，写能力未接入（S7 写需要按设备权限与序列号校验，未在无真机条件下实现）。</p>
 *
 * <p>支持的读区：DB（{@code 0x84}）、M 标志（{@code 0x83}）、输入 I（{@code 0x81}）、
 * 输出 Q（{@code 0x82}）；地址按 <b>字节</b> 给出（内部会换算成 S7 的位地址）。</p>
 *
 * <p>连接与读都有超时（{@link S7Setting#getTimeout()}）；短连接用法见
 * {@code S7ActiveCollector}（每轮重建连接，不做长连接租约）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class S7Client implements AutoCloseable {

    /**
     * 读区：数据块
     */
    public static final int AREA_DB = 0x84;

    /**
     * 读区：位存储区（M）
     */
    public static final int AREA_MK = 0x83;

    /**
     * 读区：输入
     */
    public static final int AREA_PE = 0x81;

    /**
     * 读区：输出
     */
    public static final int AREA_PA = 0x82;

    private final S7Setting setting;

    private Socket socket;

    private InputStream in;

    private OutputStream out;

    private int pduRef = 1;

    /**
     * 构造客户端（不连接）。
     *
     * @param setting 连接配置
     */
    public S7Client(S7Setting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("S7 配置不能为空");
        }
        setting.validate();
        this.setting = setting;
    }

    /**
     * 建立连接并完成参数协商。
     *
     * @throws IOException 网络或协议失败
     */
    public void connect() throws IOException {
        if (socket != null) {
            return;
        }
        Socket created = new Socket();
        try {
            created.connect(new InetSocketAddress(setting.getHost(), setting.getPort()), setting.getTimeout());
            created.setSoTimeout(setting.getTimeout());
            created.setTcpNoDelay(true);
            this.socket = created;
            this.in = created.getInputStream();
            this.out = created.getOutputStream();
            sendConnectionRequest();
            expectConnectionConfirm();
            setupCommunication();
        } catch (IOException | RuntimeException e) {
            closeQuietly(created);
            this.socket = null;
            throw e;
        }
    }

    /**
     * 是否已连接。
     *
     * @return true 表示连接已建立
     */
    public boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    /**
     * 读数据块（DB）。
     *
     * @param db      数据块号
     * @param address 起始字节地址
     * @param length  字节数（1~200）
     * @return 原始字节
     * @throws IOException 网络或协议失败
     */
    public byte[] readDb(int db, int address, int length) throws IOException {
        return readArea(AREA_DB, db, address, length);
    }

    /**
     * 读指定区。
     *
     * @param area    区代码（{@link #AREA_DB} / {@link #AREA_MK} / {@link #AREA_PE} / {@link #AREA_PA}）
     * @param db      数据块号（非 DB 区传 0）
     * @param address 起始字节地址
     * @param length  字节数（1~200）
     * @return 原始字节
     * @throws IOException 网络或协议失败
     */
    public byte[] readArea(int area, int db, int address, int length) throws IOException {
        if (!isConnected()) {
            throw new IOException("S7 连接未建立");
        }
        if (length < 1 || length > 200) {
            throw new IllegalArgumentException("S7 读长度非法（1~200 字节）: " + length);
        }
        if (address < 0 || address > 0xFFFFFF) {
            throw new IllegalArgumentException("S7 地址非法: " + address);
        }
        int ref = pduRef++ & 0xFFFF;
        byte[] request = readVarRequest(ref, area, db, address, length);
        writeFrame(request);
        byte[] response = readFrame();
        return extractReadData(response, ref, length);
    }

    @Override
    public void close() {
        Socket current = this.socket;
        this.socket = null;
        this.in = null;
        this.out = null;
        closeQuietly(current);
    }

    /**
     * 发送 COTP 连接请求（CR）：远端 TSAP 由机架/槽位推导。
     *
     * @throws IOException 写失败
     */
    private void sendConnectionRequest() throws IOException {
        int tsap = setting.remoteTsap();
        byte[] cr = new byte[]{
                0x03, 0x00, 0x00, 0x16,
                0x11, (byte) 0xE0, 0x00, 0x00, 0x00, 0x01, 0x00,
                (byte) 0xC1, 0x02, 0x01, 0x00,
                (byte) 0xC2, 0x02, (byte) ((tsap >> 8) & 0xFF), (byte) (tsap & 0xFF),
                (byte) 0xC0, 0x01, 0x0A
        };
        writeFrame(cr);
    }

    /**
     * 校验连接确认（CC）。
     *
     * @throws IOException 非 CC 或帧过短
     */
    private void expectConnectionConfirm() throws IOException {
        byte[] frame = readFrame();
        if (frame.length < 6 || frame[5] != (byte) 0xD0) {
            throw new IOException("S7 连接确认非法（期望 COTP CC 0xD0）："
                    + (frame.length > 5 ? String.format("0x%02X", frame[5]) : "帧过短"));
        }
    }

    /**
     * Setup Communication：协商 PDU 长度（480）与并行任务数（1）。
     *
     * @throws IOException 协商失败
     */
    private void setupCommunication() throws IOException {
        byte[] job = new byte[]{
                0x03, 0x00, 0x00, 0x19,
                0x02, (byte) 0xF0, (byte) 0x80,
                0x32, 0x01, 0x00, 0x00, 0x00, 0x01, 0x00, 0x08, 0x00, 0x00,
                (byte) 0xF0, 0x00, 0x00, 0x01, 0x00, 0x01, 0x01, (byte) 0xE0
        };
        writeFrame(job);
        byte[] frame = readFrame();
        if (frame.length < 9 || frame[7] != 0x32 || frame[8] != 0x03) {
            throw new IOException("S7 通信协商失败（期望 Ack_Data）");
        }
    }

    /**
     * 构造 Read Var 请求（单条目，S7ANY + BYTE 传输尺寸）。
     *
     * @param ref     PDU 引用
     * @param area    区
     * @param db      数据块号
     * @param address 起始字节地址
     * @param length  字节数
     * @return 完整 TPKT 帧
     */
    private static byte[] readVarRequest(int ref, int area, int db, int address, int length) {
        int bitAddress = address * 8;
        byte[] f = new byte[31];
        f[0] = 0x03;
        f[1] = 0x00;
        f[2] = 0x00;
        f[3] = 0x1F;
        f[4] = 0x02;
        f[5] = (byte) 0xF0;
        f[6] = (byte) 0x80;
        f[7] = 0x32;
        f[8] = 0x01;
        f[9] = 0x00;
        f[10] = 0x00;
        f[11] = (byte) ((ref >> 8) & 0xFF);
        f[12] = (byte) (ref & 0xFF);
        f[13] = 0x00;
        f[14] = 0x0E;
        f[15] = 0x00;
        f[16] = 0x00;
        f[17] = 0x04;
        f[18] = 0x01;
        f[19] = 0x12;
        f[20] = 0x0A;
        f[21] = 0x10;
        f[22] = 0x02;
        f[23] = (byte) ((length >> 8) & 0xFF);
        f[24] = (byte) (length & 0xFF);
        f[25] = (byte) ((db >> 8) & 0xFF);
        f[26] = (byte) (db & 0xFF);
        f[27] = (byte) area;
        f[28] = (byte) ((bitAddress >> 16) & 0xFF);
        f[29] = (byte) ((bitAddress >> 8) & 0xFF);
        f[30] = (byte) (bitAddress & 0xFF);
        return f;
    }

    /**
     * 从 Ack_Data 里提取读结果。
     *
     * @param frame   响应帧
     * @param ref     期望的 PDU 引用
     * @param expected 期望字节数
     * @return 数据字节
     * @throws IOException 结构非法或设备返回错误
     */
    private static byte[] extractReadData(byte[] frame, int ref, int expected) throws IOException {
        if (frame.length < 19 || frame[7] != 0x32) {
            throw new IOException("S7 读响应非法（缺少 S7 头）");
        }
        int pduType = frame[8] & 0xFF;
        int respRef = ((frame[11] & 0xFF) << 8) | (frame[12] & 0xFF);
        if (respRef != ref) {
            throw new IOException("S7 响应 PDU 引用不匹配: 期望 " + ref + "，实际 " + respRef);
        }
        if (pduType == 0x07) {
            throw new IOException("S7 设备返回错误响应（Ack_Data 之外的 PDU 类型 0x07）");
        }
        if (pduType != 0x03) {
            throw new IOException("S7 读响应 PDU 类型非法: 0x" + Integer.toHexString(pduType));
        }
        int paramLen = ((frame[13] & 0xFF) << 8) | (frame[14] & 0xFF);
        int dataStart = 7 + 12 + paramLen;
        if (dataStart + 4 > frame.length) {
            throw new IOException("S7 读响应缺少数据项");
        }
        int returnCode = frame[dataStart] & 0xFF;
        if (returnCode != 0xFF) {
            throw new IOException("S7 读失败，返回码: 0x" + Integer.toHexString(returnCode));
        }
        int transport = frame[dataStart + 1] & 0xFF;
        int lengthBits = ((frame[dataStart + 2] & 0xFF) << 8) | (frame[dataStart + 3] & 0xFF);
        int byteCount = transport == 0x03 ? (lengthBits + 7) / 8 : lengthBits / 8;
        byte[] data = new byte[byteCount];
        int available = Math.min(byteCount, frame.length - (dataStart + 4));
        System.arraycopy(frame, dataStart + 4, data, 0, available);
        if (available != expected) {
            throw new IOException("S7 读数据长度不符: 期望 " + expected + " 字节，实际 " + available);
        }
        return data;
    }

    /**
     * 写一整帧。
     *
     * @param frame 帧
     * @throws IOException 写失败
     */
    private void writeFrame(byte[] frame) throws IOException {
        out.write(frame);
        out.flush();
    }

    /**
     * 读一整帧：先读 4 字节 TPKT 头取长度，再读剩余部分。
     *
     * @return 帧（含 TPKT 头）
     * @throws IOException 读失败或长度非法
     */
    private byte[] readFrame() throws IOException {
        byte[] header = readExactly(4);
        int length = ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (length < 7 || length > 8 * 1024 * 1024) {
            throw new IOException("S7 TPKT 长度非法: " + length);
        }
        byte[] body = readExactly(length - 4);
        byte[] frame = new byte[length];
        System.arraycopy(header, 0, frame, 0, 4);
        System.arraycopy(body, 0, frame, 4, body.length);
        return frame;
    }

    private byte[] readExactly(int count) throws IOException {
        byte[] buffer = new byte[count];
        int read = 0;
        while (read < count) {
            int n = in.read(buffer, read, count - read);
            if (n < 0) {
                throw new IOException("S7 响应不完整: 期望 " + count + " 字节，已读 " + read);
            }
            read += n;
        }
        return buffer;
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
            // 关闭失败无补救动作
        }
    }
}
