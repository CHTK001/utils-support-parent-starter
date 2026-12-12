package com.chua.opentelemetry.support.otlp;

import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import lombok.extern.slf4j.Slf4j;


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
 *   <li>{@link #create(OtlpSetting)}：从设置直接组装处理器，未配置端点或协议不支持时返回 null
 *       （调用方回落内存导出器，装配期不抛错）。</li>
 * </ul>
 * <p>
 * 配置绑定在 Spring 层 {@code spring-support-apm-opentelemetry-starter} 的
 * {@code plugin.otlp.*}（{@code OtlpProperties}），由 {@code OpenTelemetryApmAutoConfiguration}
 * 注入到 {@code OpenTelemetryClient}；本模块不读配置。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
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
     * 从配置对象创建导出处理器；未配置端点或协议不支持时返回 null（调用方回落内存导出器）。
     * <p>协议不支持（非 http/json）在此软降级而非抛错：装配期抛错会让整个宿主启动失败，
     * 与「未配置端点回落内存」同口径——观测能力失效绝不能带崩业务启动。
     * 显式调用 {@link #exporter} / {@link #processor} 时仍抛错，便于调用方发现配置错误。</p>
     *
     * @param setting 设置
     * @return 处理器，未配置/协议不支持返回 null
     */
    public static SpanProcessor create(OtlpSetting setting) {
        if (setting == null || !setting.usable()) {
            return null;
        }
        if (!OtlpSetting.PROTOCOL_JSON.equalsIgnoreCase(setting.protocol())) {
            log.warn("[OTLP] 协议 {} 不支持（仅 http/json），回落内存导出器", setting.protocol());
            return null;
        }
        return processor(setting);
    }
}
