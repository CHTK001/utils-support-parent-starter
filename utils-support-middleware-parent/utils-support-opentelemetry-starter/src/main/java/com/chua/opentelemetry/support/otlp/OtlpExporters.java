package com.chua.opentelemetry.support.otlp;

import com.chua.common.support.utils.StringUtils;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.util.Map;

/**
 * OTLP 导出门户。
 * <p>
 * 调用方只经本类创建 OTLP 导出能力，不直接 new 实现类：
 * </p>
 * <ul>
 *   <li>{@link #exporter(OtlpSetting)}：取 {@link SpanExporter}，需要自己控制
 *       {@code SpanProcessor} 时用；</li>
 *   <li>{@link #processor(OtlpSetting)}：取 {@link SpanProcessor}，推荐路径——
 *       后台批量导出，不阻塞业务线程（OTLP 是网络传输，同步导出会把延迟压进业务）；</li>
 *   <li>{@link #create(String, String, String, long, String)}：从配置值直接组装处理器，
 *       未配置端点返回 null（调用方回落内存导出器）。</li>
 * </ul>
 * <p>
 * 配置绑定在 {@code OpenTelemetryProperties.otlp}，由
 * {@code OpenTelemetryAutoConfiguration} 注入到 {@code OpenTelemetryClient}。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class OtlpExporters {

    /**
     * 无参禁止构造
     */
    private OtlpExporters() {
    }

    /**
     * 创建 OTLP 导出器
     *
     * @param setting 设置
     * @return 导出器
     */
    public static SpanExporter exporter(OtlpSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("OtlpSetting 不能为 null");
        }
        setting.validate();
        return new OtlpSpanExporter(setting);
    }

    /**
     * 创建 OTLP 导出处理器（批量）
     *
     * @param setting 设置
     * @return 处理器
     */
    public static SpanProcessor processor(OtlpSetting setting) {
        return BatchSpanProcessor.builder(exporter(setting))
                .setScheduleDelay(java.time.Duration.ofMillis(5_000L))
                .setExporterTimeout(java.time.Duration.ofMillis(setting.timeoutMs()))
                .setMaxQueueSize(2048)
                .setMaxExportBatchSize(512)
                .build();
    }

    /**
     * 从配置值创建导出处理器；未配置端点时返回 null（调用方回落内存导出器）
     *
     * @param endpoint    端点，可空
     * @param publicKey   Basic 用户名，可空
     * @param secretKey   Basic 口令，可空
     * @param timeoutMs   超时毫秒
     * @param compression 压缩方式
     * @return 处理器，未配置返回 null
     */
    public static SpanProcessor create(String endpoint, String publicKey, String secretKey,
                                       long timeoutMs, String compression) {
        if (StringUtils.isBlank(endpoint)) {
            return null;
        }
        return processor(new OtlpSetting(endpoint, OtlpSetting.PROTOCOL_JSON, Map.of(),
                publicKey, secretKey, compression, timeoutMs));
    }
}
