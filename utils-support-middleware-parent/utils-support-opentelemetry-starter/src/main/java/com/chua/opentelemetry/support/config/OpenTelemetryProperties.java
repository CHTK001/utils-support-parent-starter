package com.chua.opentelemetry.support.config;

import com.chua.opentelemetry.support.otlp.OtlpSetting;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OpenTelemetry 配置属性
 * <p>
 * 前缀 {@code opentelemetry}, 自动装配时用于创建默认 {@link com.chua.opentelemetry.support.client.OpenTelemetryClient}
 * 与 {@link com.chua.opentelemetry.support.engine.OpenTelemetryEngine}。
 * </p>
 * <h3>策略</h3>
 * <ul>
 *   <li>{@code opentelemetry.sampler}：always_on / always_off / parent_based / trace_id_ratio</li>
 *   <li>{@code opentelemetry.ratio}：trace_id_ratio 时使用，0.0 ~ 1.0（缺省 1.0）</li>
 *   <li>{@code opentelemetry.url}：已归档，当前版本内存导出 Span，OTA 升级后用于 OTLP 推送</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.50
 */
@Data
@ConfigurationProperties(prefix = "opentelemetry")
public class OpenTelemetryProperties {

    /**
     * 是否启用
     */
    private boolean enabled = true;

    /**
     * 服务名称, 用于 {@link com.chua.opentelemetry.support.client.OpenTelemetryClient}
     * 内部 {@code InstrumentationScopeInfo} 的标识
     */
    private String serviceName = "unknown-service";

    /**
     * 采样策略, 详见 {@link OpenTelemetrySampler#of(String, double)}
     */
    private String sampler = "always_on";

    /**
     * 采样概率, {@code trace_id_ratio} 策略时有效
     */
    private double ratio = 1.0;

    /**
     * OTLP/日志接收地址, 当前版本作参数占位, 实际 Span 缓存到内存
     *
     * @deprecated 由 {@link #otlp} 取代；保留字段只为兼容旧配置，装配时不再读取
     */
    @Deprecated(since = "4.0.0.51")
    private String url;

    /**
     * OTLP 导出配置
     */
    private Otlp otlp = new Otlp();

    /**
     * OTLP 导出配置
     */
    @Data
    public static class Otlp {

        /**
         * 是否启用 OTLP 外发。false（默认）时维持内存导出 + 本地查询。
         */
        private boolean enabled = false;

        /**
         * OTLP/HTTP 基础地址或完整 traces 地址。留空表示不导出。
         */
        private String endpoint;

        /**
         * Basic 认证用户名，可空
         */
        private String publicKey;

        /**
         * Basic 认证口令，可空
         */
        private String secretKey;

        /**
         * 压缩方式：{@code gzip} 或空
         */
        private String compression;

        /**
         * 单次导出超时毫秒
         */
        private long timeoutMs = OtlpSetting.DEFAULT_TIMEOUT;
    }
}
