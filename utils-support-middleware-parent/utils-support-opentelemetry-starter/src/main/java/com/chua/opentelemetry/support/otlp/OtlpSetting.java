package com.chua.opentelemetry.support.otlp;

import com.chua.common.support.utils.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * OTLP 导出设置（不可变）。
 * <p>
 * 只描述「把 Span 送到哪里、怎么认证」，不持有 SDK 对象，便于
 * {@code plugin.logger.opentelemetry.*} 配置绑定后转成实例交给 {@link OtlpExporters}。
 * </p>
 * <h3>端点口径</h3>
 * <ul>
 *   <li>写基础地址（如 {@code http://oap:4318}）时，由 {@link #tracesEndpoint()} 自动补
 *       {@code /v1/traces}；</li>
 *   <li>已经写到 {@code /v1/traces} 的原样使用（OTLP 规范：通用端点变量自动追加
 *       信号路径，信号专用端点变量必须写全）。</li>
 * </ul>
 *
 * @param endpoint    OTLP/HTTP 基础地址或完整 traces 地址
 * @param protocol    传输协议，当前只支持 {@code http/json}
 * @param headers     附加请求头（认证头由 {@link #resolvedHeaders()} 合并）
 * @param publicKey   Basic 认证用户名，可空
 * @param secretKey   Basic 认证口令，可空
 * @param compression 压缩方式：{@code gzip} 或空（不压缩）
 * @param timeoutMs   单次导出超时毫秒，{@code <=0} 用默认值
 * @param connector   传输连接器 SPI 名：{@code http}（默认）/ {@code skywalking-11.0} / {@code skywalking-10}
 * @author CH
 * @since 4.0.0.51
 */
public record OtlpSetting(String endpoint,
                          String protocol,
                          Map<String, String> headers,
                          String publicKey,
                          String secretKey,
                          String compression,
                          long timeoutMs,
                          String connector) {

    /**
     * 默认协议
     */
    public static final String PROTOCOL_JSON = "http/json";

    /**
     * 默认超时（毫秒）
     */
    public static final long DEFAULT_TIMEOUT = 10_000L;

    /**
     * OTLP traces 信号路径
     */
    private static final String TRACES_PATH = "/v1/traces";

    /**
     * OTLP logs 信号路径
     */
    private static final String LOGS_PATH = "/v1/logs";

    public OtlpSetting {
        endpoint = endpoint == null ? "" : endpoint.trim();
        protocol = StringUtils.isBlank(protocol) ? PROTOCOL_JSON : protocol.trim();
        headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
        publicKey = publicKey == null ? "" : publicKey.trim();
        secretKey = secretKey == null ? "" : secretKey.trim();
        compression = compression == null ? "" : compression.trim();
        if (timeoutMs <= 0) {
            timeoutMs = DEFAULT_TIMEOUT;
        }
        connector = StringUtils.isBlank(connector) ? "http" : connector.trim();
    }

    /**
     * 省略连接器的构造：默认 {@code http}
     *
     * @param endpoint    OTLP/HTTP 基础地址或完整 traces 地址
     * @param protocol    传输协议
     * @param headers     附加请求头
     * @param publicKey   Basic 用户名
     * @param secretKey   Basic 口令
     * @param compression 压缩方式
     * @param timeoutMs   超时毫秒
     */
    public OtlpSetting(String endpoint, String protocol, Map<String, String> headers,
                       String publicKey, String secretKey, String compression, long timeoutMs) {
        this(endpoint, protocol, headers, publicKey, secretKey, compression, timeoutMs, "http");
    }

    /**
     * 通用 OTLP 设置（无凭据）
     *
     * @param endpoint 端点
     * @return 设置
     */
    public static OtlpSetting of(String endpoint) {
        return new OtlpSetting(endpoint, PROTOCOL_JSON, Map.of(), "", "", "", DEFAULT_TIMEOUT, "http");
    }

    /**
     * 完整 OTLP 设置（凭据/压缩/超时/连接器齐全）。
     * <p>日志桥与链路必须共用同一份设置：端点之外，连接器与认证若不一致，
     * 会出现 Span 成功外发、日志 401 或投错后端的静默分叉。</p>
     *
     * @param endpoint    基础地址或完整信号地址
     * @param publicKey   Basic 用户名，可空
     * @param secretKey   Basic 口令，可空
     * @param compression 压缩方式，可空
     * @param timeoutMs   超时毫秒，{@code <=0} 用默认
     * @param connector   传输连接器 SPI 名，可空（默认 {@code http}）
     * @return 设置
     */
    public static OtlpSetting of(String endpoint, String publicKey, String secretKey,
                                 String compression, long timeoutMs, String connector) {
        return new OtlpSetting(endpoint, PROTOCOL_JSON, Map.of(), publicKey, secretKey,
                compression, timeoutMs, connector);
    }

    /**
     * 派生只带新端点的副本（保留协议/认证/压缩/连接器）。
     *
     * @param newEndpoint 新端点
     * @return 新设置
     */
    public OtlpSetting withEndpoint(String newEndpoint) {
        return new OtlpSetting(newEndpoint, protocol, headers, publicKey, secretKey,
                compression, timeoutMs, connector);
    }

    /**
     * 是否配置了可用端点
     *
     * @return 可导出返回 true
     */
    public boolean usable() {
        return StringUtils.isNotBlank(endpoint);
    }

    /**
     * 规整后的 traces 端点。
     * <p>先剥尾部多余斜杠，再剥可能误写的另一信号后缀（{@code /v1/logs}），
     * 最后按目标信号补全——避免出现 {@code //v1/traces} 或 {@code /v1/traces/v1/logs} 双写。</p>
     *
     * @return 以 {@code /v1/traces} 结尾的地址
     */
    public String tracesEndpoint() {
        String url = stripBase(endpoint);
        return url + TRACES_PATH;
    }

    /**
     * 规整后的 logs 端点。
     *
     * <p>与 {@link #tracesEndpoint()} 同口径：先剥尾斜杠与另一信号后缀，再补 {@code /v1/logs}。
     * 日志与链路共用同一个 OTLP 接收端，才能在同一后端里按 traceId 把两者关联起来。</p>
     *
     * @return 以 {@code /v1/logs} 结尾的地址
     */
    public String logsEndpoint() {
        return stripBase(endpoint) + LOGS_PATH;
    }

    /**
     * 剥掉尾部斜杠与已写的任一 OTLP 信号后缀，得到纯基址。
     *
     * @param url 原始端点，可空
     * @return 基址（可空串）
     */
    private static String stripBase(String url) {
        String base = url == null ? "" : url;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        // 循环剥可能叠写的两个信号后缀，避免 /v1/traces/v1/logs 这类双写残留
        boolean changed = true;
        while (changed) {
            changed = false;
            if (base.endsWith(TRACES_PATH)) {
                base = base.substring(0, base.length() - TRACES_PATH.length());
                changed = true;
            } else if (base.endsWith(LOGS_PATH)) {
                base = base.substring(0, base.length() - LOGS_PATH.length());
                changed = true;
            }
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
        }
        return base;
    }

    /**
     * 最终请求头（附加头 + 认证 + 内容类型）
     *
     * @return 请求头
     */
    public Map<String, String> resolvedHeaders() {
        Map<String, String> merged = new LinkedHashMap<>(headers);
        merged.putIfAbsent("Content-Type", "application/json");
        if (StringUtils.isNotBlank(publicKey) || StringUtils.isNotBlank(secretKey)) {
            merged.putIfAbsent("Authorization", basic(publicKey, secretKey));
        }
        return merged;
    }

    /**
     * 是否启用 gzip
     *
     * @return 启用返回 true
     */
    public boolean gzip() {
        return "gzip".equalsIgnoreCase(compression);
    }

    /**
     * 校验协议是否被支持
     *
     * @throws IllegalArgumentException 协议不受支持时抛出
     */
    public void validate() {
        if (!PROTOCOL_JSON.equalsIgnoreCase(protocol)) {
            throw new IllegalArgumentException("OTLP 当前只支持 http/json: " + protocol);
        }
        if (!usable()) {
            throw new IllegalArgumentException("OTLP 端点不能为空");
        }
    }

    /**
     * Basic 认证头
     *
     * @param username 用户名
     * @param password 口令
     * @return {@code Basic xxx}
     */
    private static String basic(String username, String password) {
        String raw = Objects.toString(username, "") + ":" + Objects.toString(password, "");
        return "Basic " + java.util.Base64.getEncoder()
                .encodeToString(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
