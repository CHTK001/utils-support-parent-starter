package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Locale;
import java.util.Map;

/**
 * W3C Trace Context 解析器（{@code traceparent}）。
 *
 * <p>格式：{@code 00-<32hex traceId>-<16hex spanId>-<2hex flags>}；解析时对大小写不敏感，
 * flags 最低位为 1 表示采样。也支持从 KV 载体读取 {@value TraceFlow#TRACEPARENT}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"w3c", "traceparent"})
public class W3cTraceParser implements TraceParser {

    /**
     * 版本前缀（当前规范只认 00）
     */
    private static final String VERSION = "00";

    @Override
    public String name() {
        return "w3c";
    }

    @Override
    public boolean supports(String carrier) {
        if (carrier == null) {
            return false;
        }
        String value = carrier.trim();
        String[] parts = value.split("-");
        return parts.length == 4 && VERSION.equals(parts[0])
                && parts[1].length() == 32 && parts[2].length() == 16;
    }

    @Override
    public TraceContext parse(String carrier) {
        if (!supports(carrier)) {
            return null;
        }
        String[] parts = carrier.trim().split("-");
        boolean sampled = (Integer.parseInt(parts[3], 16) & 0x01) == 1;
        return new TraceContext(parts[1].toLowerCase(Locale.ROOT), null,
                parts[2].toLowerCase(Locale.ROOT), null, "w3c", sampled);
    }

    @Override
    public TraceContext parse(Map<String, String> carrier) {
        return carrier == null ? null : parse(carrier.get(TraceFlow.TRACEPARENT));
    }
}
