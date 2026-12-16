package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Base64;

/**
 * Base64 转化器：SkyWalking 类系统的追踪号以 base64 承载，与内部十六进制表示互转。
 *
 * <p>输入不是合法十六进制或 base64 时按原样返回，绝不抛异常打断链路传递。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"base64", "skywalking", "sw"})
public class Base64TraceConverter implements TraceConverter {

    @Override
    public String name() {
        return "base64";
    }

    @Override
    public String traceIdToWire(String traceId) {
        byte[] bytes = hexToBytes(traceId);
        return bytes == null ? traceId : Base64.getEncoder().encodeToString(bytes);
    }

    @Override
    public String traceIdFromWire(String wire) {
        if (wire == null) {
            return null;
        }
        try {
            return bytesToHex(Base64.getDecoder().decode(wire));
        } catch (IllegalArgumentException e) {
            return wire;
        }
    }

    @Override
    public String spanIdToWire(String spanId) {
        return traceIdToWire(spanId);
    }

    @Override
    public String spanIdFromWire(String wire) {
        return traceIdFromWire(wire);
    }

    /**
     * 十六进制串转字节。
     *
     * @param hex 十六进制串（可含 . - 分隔）
     * @return 字节数组；非法输入返回 {@code null}
     */
    private static byte[] hexToBytes(String hex) {
        if (hex == null) {
            return null;
        }
        String clean = hex.replace(".", "").replace("-", "");
        if (clean.isEmpty() || (clean.length() & 1) == 1) {
            return null;
        }
        byte[] bytes = new byte[clean.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int high = Character.digit(clean.charAt(i * 2), 16);
            int low = Character.digit(clean.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                return null;
            }
            bytes[i] = (byte) ((high << 4) | low);
        }
        return bytes;
    }

    /**
     * 字节转十六进制串。
     *
     * @param bytes 字节数组
     * @return 十六进制串
     */
    private static String bytesToHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            builder.append(Character.forDigit((b >> 4) & 0xF, 16));
            builder.append(Character.forDigit(b & 0xF, 16));
        }
        return builder.toString();
    }
}
