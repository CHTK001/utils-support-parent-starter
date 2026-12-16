package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Locale;

/**
 * 十六进制转化器（默认）：标识统一为小写十六进制，去掉分隔符与大小写差异。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"hex", "default"})
public class HexTraceConverter implements TraceConverter {

    @Override
    public String name() {
        return "hex";
    }

    @Override
    public String traceIdToWire(String traceId) {
        return normalize(traceId);
    }

    @Override
    public String traceIdFromWire(String wire) {
        return normalize(wire);
    }

    @Override
    public String spanIdToWire(String spanId) {
        return normalize(spanId);
    }

    @Override
    public String spanIdFromWire(String wire) {
        return normalize(wire);
    }

    /**
     * 归一：去分隔符 + 转小写。
     *
     * @param value 原值
     * @return 归一值
     */
    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        return value.replace("-", "").replace(".", "").toLowerCase(Locale.ROOT);
    }
}
