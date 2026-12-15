package com.chua.datalake.support.collector.parser;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.spi.collection.RowParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * EtherNet/IP（EIP）整包解析器：解封装头（Encapsulation Header）并透出 CIP 状态。
 *
 * <p>EIP 封装头固定 24 字节：命令（2）/长度（2）/会话句柄（4）/状态（4）/
 * 发送方上下文（8）/选项（4），均为小端。整包载荷结构：
 * {@code {command, length, session, status, context, options, cip...}}，
 * 其中 CIP 部分以 {@code cipHex} 透出原文供后续按服务码/路径细化解码。
 * 命令与 CIP 服务码另给可读名（未知给数值），不臆测厂商私有语义。</p>
 *
 * <p>校验口径：载荷不足 24 字节、声明长度与实际数据长度不一致时抛
 * {@link IllegalArgumentException}（由采集器计失败），不静默吞成 {@code value}——
 * 编码层畸形与「非 EIP 文本」必须分开，文本兜底归 {@code json/text} 解析器。</p>
 *
 * <p>按行入口不适用（EIP 是二进制整包）：{@link #parseLines} 对每行按 UTF-8
 * 整包同口径解析，单行不足长直接抛异常，与整包行为一致。</p>
 *
 * <p>SPI 别名：{@code eip}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("eip")
public class EipRowParser implements RowParser {

    /** 封装头长度（字节）。 */
    public static final int HEADER_LEN = 24;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public EipRowParser() {
    }

    @Override
    public String name() {
        return "eip";
    }

    @Override
    public List<Map<String, Object>> parseLines(List<String> lines, Map<String, Object> context) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) {
                continue;
            }
            rows.addAll(parseWhole(line.getBytes(StandardCharsets.UTF_8), context));
        }
        return rows;
    }

    @Override
    public List<Map<String, Object>> parseWhole(byte[] payload, Map<String, Object> context) {
        if (payload == null || payload.length == 0) {
            return List.of();
        }
        if (payload.length < HEADER_LEN) {
            throw new IllegalArgumentException("EIP 载荷不足封装头长度: " + payload.length + " < " + HEADER_LEN);
        }
        int command = u16le(payload, 0);
        int length = u16le(payload, 2);
        long session = u32le(payload, 4);
        long status = u32le(payload, 8);
        String senderContext = HexFormat.of().formatHex(payload, 12, 20);
        long options = u32le(payload, 20);
        if (length != payload.length - HEADER_LEN) {
            throw new IllegalArgumentException("EIP 封装长度不一致: header=" + length
                    + " actual=" + (payload.length - HEADER_LEN));
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("command", command);
        row.put("commandName", commandName(command));
        row.put("length", length);
        row.put("session", session);
        row.put("status", status);
        row.put("senderContext", senderContext);
        row.put("options", options);
        if (payload.length > HEADER_LEN) {
            byte[] cip = java.util.Arrays.copyOfRange(payload, HEADER_LEN, payload.length);
            row.put("cipHex", HexFormat.of().formatHex(cip));
            int service = cip[0] & 0x7F;
            row.put("cipService", service);
            row.put("cipServiceName", serviceName(service));
        }
        return List.of(row);
    }

    /** 常用封装命令名（未收录给数值字符串，不臆测）。 */
    static String commandName(int command) {
        return switch (command) {
            case 0x0004 -> "ListServices";
            case 0x0063 -> "ListIdentity";
            case 0x0064 -> "ListInterfaces";
            case 0x0065 -> "RegisterSession";
            case 0x0066 -> "UnRegisterSession";
            case 0x006F -> "SendRRData";
            case 0x0070 -> "SendUnitData";
            case 0x0072 -> "IndicateStatus";
            case 0x0073 -> "Cancel";
            default -> String.valueOf(command);
        };
    }

    /** 常用 CIP 服务码名（回复服务码高位 0x80 只看低 7 位）。 */
    static String serviceName(int service) {
        return switch (service) {
            case 0x01 -> "GetAttributeAll";
            case 0x02 -> "SetAttributeAll";
            case 0x04 -> "Reset";
            case 0x05 -> "Start";
            case 0x06 -> "Stop";
            case 0x0E -> "GetAttributeSingle";
            case 0x10 -> "SetAttributeSingle";
            case 0x4C -> "ReadTag";
            case 0x4D -> "WriteTag";
            case 0x4E -> "LargeForwardOpen";
            case 0x54 -> "LargeForwardClose";
            default -> String.valueOf(service);
        };
    }

    private static int u16le(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static long u32le(byte[] data, int offset) {
        return (data[offset] & 0xFFL)
                | ((data[offset + 1] & 0xFFL) << 8)
                | ((data[offset + 2] & 0xFFL) << 16)
                | ((data[offset + 3] & 0xFFL) << 24);
    }
}
