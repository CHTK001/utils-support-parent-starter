package com.chua.datalake.support.collector;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.collector.parser.EipRowParser;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * EtherNet/IP（EIP）主动采集器：短连接 TCP 轮询（注册会话 → CIP 请求 → 解封装回行），
 * 与 TCP/UDP 同口径（配置校验、解析层、计数、失败语义全部走基类）。
 *
 * <p>最小请求集（自带、不依赖外部 EIP 库）：
 * {@code RegisterSession(0x0065)} 取会话句柄，{@code SendRRData(0x006F)} 载
 * {@code GetAttributeSingle(0x0E)} / 按配置的服务码发 CIP 请求；响应解封装后由
 * {@code eip} 解析器出头字段（未配解析器时整包过现行展开，EIP 二进制必然走
 * {@code value} 包原文——需要结构化请显式配 {@code parser=eip}）。
 * 会话句柄每轮短连接重新注册，不做长连接会话续约（留待有真实设备口径时再加）。</p>
 *
 * <pre>{@code
 * {"type":"eip","kind":"active","sources":["plc-1"],"config":{
 *   "host":"192.168.1.10","port":44818,"service":"0E","path":"20 04 24 01 2C 01",
 *   "request":"2C 01","timeout":3000,"context":"datalake"}}
 * }</pre>
 *
 * <p>{@code service} 缺省 {@code 0E}（GetAttributeSingle）；{@code path} 为 CIP
 * 路径字节（十六进制串，空格分隔可有可无，缺省类/实例/属性三段
 * {@code 20 04 24 01 2C 01}）；{@code request} 为可选附加 CIP 字节（十六进制串，
 * 缺省为空报文即只发服务码+路径）。会话注册失败/响应封装非法时整轮计失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("eip")
public class EipActiveCollector extends AbstractPollingCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "EIP";

    /**
     * EIP 缺省端口（44818）。
     */
    private static final int DEFAULT_PORT = 44818;

    private volatile String host = "127.0.0.1";

    private volatile int port = DEFAULT_PORT;

    private volatile int service = 0x0E;

    private volatile byte[] cipPath = new byte[]{(byte) 0x20, 0x04, 0x24, 0x01, 0x2C, 0x01};

    private volatile byte[] cipExtra = new byte[0];

    private volatile int timeoutMillis = 3_000;

    /**
     * 发送方上下文（8 字节 ASCII，截断/补零到 8）；缺省 {@code datalake}。
     */
    private volatile String senderContext = "datalake";

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public EipActiveCollector() {
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return port;
    }

    @Override
    void validateConfig() {
        if (blank(host)) {
            throw new IllegalStateException("EIP 采集器缺少 host 配置");
        }
        if (port <= 0) {
            throw new IllegalStateException("EIP 采集器端口非法: " + port);
        }
        if (cipPath == null || cipPath.length == 0) {
            throw new IllegalStateException("EIP 采集器缺少 CIP 路径配置（path）");
        }
    }

    @Override
    void applyConfig(Map<String, Object> config) {
        String text = textOf(config, "host");
        if (text != null) {
            host = text;
        }
        Integer value = intOf(config, "port");
        if (value != null && value > 0) {
            port = value;
        }
        text = textOf(config, "service");
        if (text != null) {
            service = parseHexInt(text, service);
        }
        text = textOf(config, "path");
        if (text != null) {
            cipPath = parseHexBytes(text);
        }
        text = textOf(config, "request");
        if (text != null) {
            cipExtra = parseHexBytes(text);
        }
        value = intOf(config, "timeout");
        if (value == null) {
            value = intOf(config, "timeoutMillis");
        }
        if (value != null && value > 0) {
            timeoutMillis = value;
        }
        text = textOf(config, "context");
        if (text != null) {
            senderContext = text;
        }
    }

    @Override
    Map<String, Object> extraStatus() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("host", host);
        extra.put("port", port);
        extra.put("service", String.format("%02X", service));
        extra.put("pathHex", hex(cipPath));
        return extra;
    }

    @Override
    List<Map<String, Object>> fetch(Map<String, Object> context) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            long session = registerSession(out, in);
            byte[] response = sendRrData(out, in, session);
            // 解码归解析层：配了 parser 走 RowParser 整包解析；未配时 EIP 二进制整包
            // 直接走 eip 解析器出封装头字段（本协议自带解析的缺省口径），
            // 不按文本包 value——那会把会话句柄与状态码埋进原文不可见。
            List<Map<String, Object>> parsed = parseWholeViaParser(response, context);
            if (parsed != null) {
                return parsed;
            }
            return new EipRowParser().parseWhole(response, context);
        }
    }

    /** 注册会话：发 RegisterSession 封装帧，回帧取会话句柄（状态非 0 判失败）。 */
    private long registerSession(OutputStream out, InputStream in) throws Exception {
        byte[] frame = frame(0x0065, 0, new byte[]{0x01, 0x00, 0x00, 0x00});
        out.write(frame);
        out.flush();
        byte[] response = readFrame(in);
        long status = u32le(response, 8);
        if (status != 0) {
            throw new IllegalStateException("EIP 注册会话失败: status=" + status);
        }
        return u32le(response, 4);
    }

    /** 发 SendRRData 载 CIP 请求（服务码 + 路径 + 附加字节），回帧即本轮响应整包。 */
    private byte[] sendRrData(OutputStream out, InputStream in, long session) throws Exception {
        byte[] cip = new byte[1 + cipPath.length + cipExtra.length];
        cip[0] = (byte) service;
        System.arraycopy(cipPath, 0, cip, 1, cipPath.length);
        System.arraycopy(cipExtra, 0, cip, 1 + cipPath.length, cipExtra.length);
        // UnconnectedDataItemTPDU: item count(2) + type id 0x00A1(2) + length(2)
        byte[] rr = new byte[6 + cip.length];
        rr[0] = 0x02;
        rr[1] = 0x00;
        rr[2] = (byte) 0xA1;
        rr[3] = 0x00;
        rr[4] = (byte) (cip.length & 0xFF);
        rr[5] = (byte) ((cip.length >> 8) & 0xFF);
        System.arraycopy(cip, 0, rr, 6, cip.length);
        out.write(frame(0x006F, session, rr));
        out.flush();
        byte[] response = readFrame(in);
        long status = u32le(response, 8);
        if (status != 0) {
            throw new IllegalStateException("EIP SendRRData 失败: status=" + status);
        }
        return response;
    }

    /** 封装头（24 字节，小端）+ 数据体；发送方上下文固定本采集器配置。 */
    private byte[] frame(int command, long session, byte[] body) {
        byte[] frame = new byte[24 + body.length];
        put16(frame, 0, command);
        put16(frame, 2, body.length);
        put32(frame, 4, session);
        byte[] ctx = senderContext.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(ctx, 0, frame, 12, Math.min(8, ctx.length));
        System.arraycopy(body, 0, frame, 24, body.length);
        return frame;
    }

    /** 读一帧：先读 24 字节头取声明长度，再补齐数据体（短读补读，不足判失败）。 */
    private static byte[] readFrame(InputStream in) throws Exception {
        byte[] header = readExactly(in, 24);
        int length = (header[2] & 0xFF) | ((header[3] & 0xFF) << 8);
        byte[] body = readExactly(in, length);
        byte[] all = new byte[24 + length];
        System.arraycopy(header, 0, all, 0, 24);
        System.arraycopy(body, 0, all, 24, length);
        return all;
    }

    private static byte[] readExactly(InputStream in, int count) throws Exception {
        byte[] buffer = new byte[count];
        int read = 0;
        while (read < count) {
            int n = in.read(buffer, read, count - read);
            if (n < 0) {
                throw new IllegalStateException("EIP 响应不完整: 期望 " + count + " 字节，已读 " + read);
            }
            read += n;
        }
        return buffer;
    }

    private static void put16(byte[] target, int offset, int value) {
        target[offset] = (byte) (value & 0xFF);
        target[offset + 1] = (byte) ((value >> 8) & 0xFF);
    }

    private static void put32(byte[] target, int offset, long value) {
        target[offset] = (byte) (value & 0xFF);
        target[offset + 1] = (byte) ((value >> 8) & 0xFF);
        target[offset + 2] = (byte) ((value >> 16) & 0xFF);
        target[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static int u32le(byte[] data, int offset) {
        return (int) ((data[offset] & 0xFFL)
                | ((data[offset + 1] & 0xFFL) << 8)
                | ((data[offset + 2] & 0xFFL) << 16)
                | ((data[offset + 3] & 0xFFL) << 24));
    }

    /** 十六进制串（空格可有可无；奇数长度或非法字符抛可读异常）转字节数组。 */
    static byte[] parseHexBytes(String text) {
        String compact = text.replaceAll("\\s+", "").trim();
        if (compact.isEmpty()) {
            return new byte[0];
        }
        if ((compact.length() % 2) != 0) {
            throw new IllegalStateException("EIP 十六进制串长度必须为偶数: " + text);
        }
        byte[] out = new byte[compact.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(compact.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static int parseHexInt(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim().replaceFirst("^0[xX]", ""), 16);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }
}
