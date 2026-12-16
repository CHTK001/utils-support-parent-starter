package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SkyWalking 日志形态解析器：从 {@code [TID:xxx] [SID:yyy]} 形式中提取标识。
 *
 * <p>SkyWalking 的 TID 常带多段（{@code a.b.c.d}），这里保留原文作为 traceId，
 * 需要落盘的格式由 {@link TraceConverter}（{@code skywalking}）负责。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"skywalking", "sw"})
public class SkywalkingTraceParser implements TraceParser {

    /**
     * TID 提取（前置不得为标识符字符，避免 {@code segmentId=} 这类键名被当成 TID）
     */
    private static final Pattern TID = Pattern.compile("(?<![A-Za-z0-9_])TID[:=]\\s*([A-Za-z0-9._\\-+/=]+)",
            Pattern.CASE_INSENSITIVE);

    /**
     * SID 提取（同一前置约束）
     */
    private static final Pattern SID = Pattern.compile("(?<![A-Za-z0-9_])SID[:=]\\s*([A-Za-z0-9._\\-+/=]+)",
            Pattern.CASE_INSENSITIVE);

    @Override
    public String name() {
        return "skywalking";
    }

    @Override
    public boolean supports(String carrier) {
        return carrier != null && TID.matcher(carrier).find();
    }

    @Override
    public TraceContext parse(String carrier) {
        if (carrier == null) {
            return null;
        }
        Matcher tid = TID.matcher(carrier);
        if (!tid.find()) {
            return null;
        }
        Matcher sid = SID.matcher(carrier);
        String spanId = sid.find() ? sid.group(1) : TraceFlow.generator(null).newSpanId();
        return new TraceContext(tid.group(1), null, spanId, null, "skywalking", true);
    }
}
