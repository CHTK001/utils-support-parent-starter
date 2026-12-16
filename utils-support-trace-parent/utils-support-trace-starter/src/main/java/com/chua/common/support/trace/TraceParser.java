package com.chua.common.support.trace;

import java.util.Map;

/**
 * 追踪数据解析器 SPI：把外部载体（HTTP 头、日志行、KV 串）解析为 {@link TraceContext}。
 *
 * <p>典型载体：W3C {@code traceparent}、SkyWalking 日志行 {@code [TID:xxx]}、自定义 KV 串。
 * 实现按名称注册（{@code META-INF/extensions/...TraceParser}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TraceParser {

    /**
     * 解析器名（如 {@code w3c}/{@code skywalking}/{@code key-value}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 判断能否解析该载体。
     *
     * @param carrier 载体字符串，可为 {@code null}
     * @return 可解析返回 {@code true}
     */
    boolean supports(String carrier);

    /**
     * 解析字符串载体。
     *
     * @param carrier 载体
     * @return 上下文；解析不出时返回 {@code null}
     */
    TraceContext parse(String carrier);

    /**
     * 解析 KV 载体（如 HTTP 头）。
     *
     * @param carrier 头/属性表，可为 {@code null}
     * @return 上下文；解析不出时返回 {@code null}
     */
    default TraceContext parse(Map<String, String> carrier) {
        return null;
    }
}
