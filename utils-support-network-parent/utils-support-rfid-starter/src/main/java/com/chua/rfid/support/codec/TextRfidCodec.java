package com.chua.rfid.support.codec;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.rfid.support.RfidBand;
import com.chua.rfid.support.RfidCodec;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.RfidSetting;
import com.chua.rfid.support.model.RfidLockScope;
import com.chua.rfid.support.model.RfidReadRequest;
import com.chua.rfid.support.model.RfidTag;
import com.chua.rfid.support.model.RfidWriteRequest;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 通用文本编解码（行协议）：请求与响应都是单行文本，TCP 与串口共用。
 *
 * <p>请求行（逗号分隔，行尾换行）：</p>
 * <pre>{@code
 * INV,band=UHF_EPC_GEN2,ant=0,tid=1,power=0
 * READ,band=UHF_EPC_GEN2,target=,ant=0,bank=3,addr=0,words=4,tid=1
 * WR,band=UHF_EPC_GEN2,target=,ant=0,bank=3,addr=0,data=00112233
 * LOCK,band=UHF_EPC_GEN2,target=,ant=0,scope=EPC_MEMORY
 * }</pre>
 *
 * <p>响应行：成功以 {@code OK} 起头，盘存每行一条标签
 * （{@code OK,epc=...,tid=...,rssi=-52,phase=1.2,ant=1,count=3,freq=920625}），
 * 结束以 {@code END} 起头；错误以 {@code ERR,<code>,<文本>} 起头。
 * 本口径是模块内的通用文本协议，真实厂商二进制协议（LLRP 等）走独立
 * {@link RfidCodec} 实现替换，不在本类里猜测。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"text", "generic-text"})
public class TextRfidCodec implements RfidCodec {

    /**
     * 默认频段（未指定时回落 UHF，与配置缺省一致）。
     */
    public static final RfidBand DEFAULT_BAND = RfidBand.UHF_EPC_GEN2;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public TextRfidCodec() {
    }

    @Override
    public RfidBand band() {
        return DEFAULT_BAND;
    }

    @Override
    public byte[] encodeInventory(RfidReadRequest request, RfidSetting setting) {
        StringBuilder line = new StringBuilder("INV");
        appendField(line, "band", bandOf(request == null ? null : request.band(), setting));
        appendField(line, "ant", request == null || request.antennaId() == null ? "0" : String.valueOf(request.antennaId()));
        appendField(line, "tid", request != null && request.includeTid() ? "1" : "0");
        appendField(line, "power", setting == null ? "0" : String.valueOf(setting.getPower()));
        return frame(line);
    }

    @Override
    public List<RfidTag> decodeInventory(byte[] frame) {
        String text = requireText(frame, "盘存响应");
        List<RfidTag> tags = new ArrayList<>();
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("END")) {
                continue;
            }
            if (line.startsWith("ERR")) {
                throw protocolError(line, "盘存");
            }
            if (line.startsWith("OK")) {
                RfidTag tag = parseTagLine(line);
                if (tag != null) {
                    tags.add(tag);
                }
            }
        }
        return tags;
    }

    @Override
    public byte[] encodeRead(RfidReadRequest request, RfidSetting setting) {
        StringBuilder line = new StringBuilder("READ");
        appendField(line, "band", bandOf(request == null ? null : request.band(), setting));
        appendField(line, "target", request == null || request.targetEpc() == null ? "" : request.targetEpc());
        appendField(line, "ant", request == null || request.antennaId() == null ? "0" : String.valueOf(request.antennaId()));
        appendField(line, "bank", String.valueOf(request == null ? 0 : request.userBank()));
        appendField(line, "addr", String.valueOf(request == null ? 0 : request.userAddress()));
        appendField(line, "words", String.valueOf(request == null ? 0 : request.userWordCount()));
        appendField(line, "tid", request != null && request.includeTid() ? "1" : "0");
        if (request != null && request.accessPassword() != null) {
            appendField(line, "pwd", HexFormat.of().formatHex(request.accessPassword()).toUpperCase());
        }
        return frame(line);
    }

    @Override
    public RfidTag decodeRead(byte[] frame) {
        String text = requireText(frame, "读响应");
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("END")) {
                continue;
            }
            if (line.startsWith("ERR")) {
                throw protocolError(line, "读标签");
            }
            if (line.startsWith("OK")) {
                RfidTag tag = parseTagLine(line);
                if (tag != null) {
                    return tag;
                }
            }
        }
        throw new RfidException("RFID 读响应无标签行: " + firstLine(text));
    }

    @Override
    public byte[] encodeWrite(RfidWriteRequest request, RfidSetting setting) {
        StringBuilder line = new StringBuilder("WR");
        appendField(line, "band", bandOf(request == null ? null : request.band(), setting));
        appendField(line, "target", request == null || request.targetEpc() == null ? "" : request.targetEpc());
        appendField(line, "ant", request == null || request.antennaId() == null ? "0" : String.valueOf(request.antennaId()));
        appendField(line, "bank", String.valueOf(request == null ? 0 : request.userBank()));
        appendField(line, "addr", String.valueOf(request == null ? 0 : request.userAddress()));
        appendField(line, "data", request == null ? "" : HexFormat.of().formatHex(request.data()).toUpperCase());
        if (request != null && request.accessPassword() != null) {
            appendField(line, "pwd", HexFormat.of().formatHex(request.accessPassword()).toUpperCase());
        }
        return frame(line);
    }

    @Override
    public byte[] encodeLock(RfidWriteRequest request, RfidLockScope scope, RfidSetting setting) {
        StringBuilder line = new StringBuilder("LOCK");
        appendField(line, "band", bandOf(request == null ? null : request.band(), setting));
        appendField(line, "target", request == null || request.targetEpc() == null ? "" : request.targetEpc());
        appendField(line, "ant", request == null || request.antennaId() == null ? "0" : String.valueOf(request.antennaId()));
        appendField(line, "scope", scope == null ? RfidLockScope.OPEN.name() : scope.name());
        if (request != null && request.accessPassword() != null) {
            appendField(line, "pwd", HexFormat.of().formatHex(request.accessPassword()).toUpperCase());
        }
        return frame(line);
    }

    @Override
    public void decodeAck(byte[] frame) {
        String text = requireText(frame, "确认响应");
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("END")) {
                continue;
            }
            if (line.startsWith("ERR")) {
                throw protocolError(line, "写确认");
            }
            if (line.startsWith("OK")) {
                return;
            }
        }
        throw new RfidException("RFID 确认响应畸形: " + firstLine(text));
    }

    /**
     * 解析一行标签文本为 {@link RfidTag}。
     *
     * @param line 标签行（{@code OK,key=value,...}）
     * @return 标签读数；缺 epc 返回 null（由调用方决定算无标签还是畸形）
     */
    static RfidTag parseTagLine(String line) {
        java.util.Map<String, String> fields = parseFields(line);
        String epc = fields.get("epc");
        if (epc == null || epc.isBlank()) {
            return null;
        }
        Integer rssi = parseInt(fields.get("rssi"));
        Double phase = parseDouble(fields.get("phase"));
        Integer antenna = parseInt(fields.get("ant"));
        int count = parseIntOr(fields.get("count"), 1);
        Integer freq = parseInt(fields.get("freq"));
        String userData = fields.get("user");
        if (userData == null) {
            userData = fields.get("userData");
        }
        return new RfidTag(epc, fields.get("tid"), rssi, phase, antenna, count, freq,
                userData, System.currentTimeMillis());
    }

    /**
     * 解析 {@code ,key=value} 字段表。
     *
     * @param line 原始行
     * @return 字段表（键小写）
     */
    static java.util.Map<String, String> parseFields(String line) {
        java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        if (line == null) {
            return fields;
        }
        for (String part : line.split(",")) {
            String item = part.trim();
            int eq = item.indexOf('=');
            if (eq > 0) {
                fields.put(item.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT),
                        item.substring(eq + 1).trim());
            }
        }
        return fields;
    }

    /**
     * 把错误行转成异常。
     *
     * @param line    错误行
     * @param command 命令中文名
     * @return 异常
     */
    static RfidException protocolError(String line, String command) {
        String[] parts = line.split(",", 3);
        int code = 0;
        String detail = line;
        if (parts.length >= 2) {
            try {
                code = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException ignored) {
                code = 0;
            }
        }
        if (parts.length >= 3) {
            detail = parts[2].trim();
        }
        if (code != 0) {
            return new RfidException(code, "RFID " + command + "失败: " + detail
                    + " (错误码=0x" + Integer.toHexString(code & 0xFF) + " " + RfidException.describe(code) + ")");
        }
        return new RfidException("RFID " + command + "失败: " + detail);
    }

    private static byte[] frame(StringBuilder line) {
        return (line.toString() + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static void appendField(StringBuilder line, String key, String value) {
        line.append(',').append(key).append('=').append(value == null ? "" : value2(value));
    }

    private static String value2(String value) {
        return value.replace(",", " ").replace("\n", " ");
    }

    private static String bandOf(RfidBand requestBand, RfidSetting setting) {
        RfidBand band = requestBand != null ? requestBand
                : (setting == null ? null : setting.getBand());
        return band == null ? DEFAULT_BAND.name() : band.name();
    }

    private static String requireText(byte[] frame, String what) {
        if (frame == null || frame.length == 0) {
            throw new RfidException("RFID " + what + "为空帧");
        }
        return new String(frame, StandardCharsets.UTF_8);
    }

    private static String firstLine(String text) {
        int newline = text.indexOf('\n');
        return newline >= 0 ? text.substring(0, newline).trim() : text.trim();
    }

    private static Integer parseInt(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int parseIntOr(String value, int fallback) {
        Integer parsed = parseInt(value);
        return parsed == null ? fallback : parsed;
    }

    private static Double parseDouble(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
