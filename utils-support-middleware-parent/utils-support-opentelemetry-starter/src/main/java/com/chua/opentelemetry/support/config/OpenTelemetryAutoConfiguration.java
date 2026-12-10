package com.chua.opentelemetry.support.config;

import com.chua.opentelemetry.support.client.OpenTelemetryClient;
import com.chua.opentelemetry.support.client.OpenTelemetryClientHolder;
import com.chua.opentelemetry.support.engine.OpenTelemetryEngine;
import com.chua.opentelemetry.support.otlp.OtlpExporters;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * OpenTelemetry 自动配置
 * <p>
 * 默认注册 {@link OpenTelemetryClient} 与 {@link OpenTelemetryEngine},
 * 可通过 {@code opentelemetry.enabled=false} 关闭。
 * </p>
 *
 * @author CH
 * @since 4.0.0.50
 */
@Slf4j
@AutoConfiguration
@EnableConfigurationProperties(OpenTelemetryProperties.class)
@ConditionalOnProperty(prefix = "opentelemetry", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OpenTelemetryAutoConfiguration implements DisposableBean {

    /**
     * 创建默认 OpenTelemetry 客户端
     * <p>未配置 {@code opentelemetry.otlp.enabled} 时使用内存导出器缓存 Span 并开放
     * {@link OpenTelemetryClient#traces()} 查询；启用 OTLP 时改用批量导出处理器，
     * 本地内存查询关闭（数据走 OTLP 外发，读侧用对应 {@code OtnlEngine}）。</p>
     *
     * @param properties 配置
     * @return 客户端
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public OpenTelemetryClient openTelemetryClient(OpenTelemetryProperties properties) {
        OpenTelemetryClient.OpenTelemetryClientBuilder builder = OpenTelemetryClient.builder()
                .serviceName(properties.getServiceName())
                .sampler(OpenTelemetrySampler.of(properties.getSampler(), properties.getRatio()));
        var otlp = properties.getOtlp();
        if (otlp != null && otlp.isEnabled()) {
            var processor = OtlpExporters.create(otlp.getEndpoint(), otlp.getPublicKey(),
                    otlp.getSecretKey(), otlp.getTimeoutMs(), otlp.getCompression());
            if (processor != null) {
                builder.spanProcessor(processor);
                log.info("[OpenTelemetry] OTLP 外发已启用: endpoint={}", otlp.getEndpoint());
            } else {
                log.warn("[OpenTelemetry] opentelemetry.otlp.enabled=true 但端点为空，回落内存导出");
            }
        }
        OpenTelemetryClient client = builder.build();
        log.info("[OpenTelemetry] 客户端初始化: {} (采样器 {}, 采样比 {})",
                properties.getServiceName(), properties.getSampler(), properties.getRatio());
        // 登记给 SPI 的 OtnlEngine 使用（引擎是 SPI 无参构造，拿不到 Spring Bean）
        OpenTelemetryClientHolder.register(client);
        return client;
    }

    /**
     * 创建默认 OpenTelemetry 引擎
     * <p>显式声明销毁回调, 容器关闭时释放引擎登记的数据源与其底层 SDK 工作线程。</p>
     *
     * @param client 默认客户端
     * @return 引擎
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public OpenTelemetryEngine openTelemetryEngine(OpenTelemetryClient client) {
        var engine = new OpenTelemetryEngine();
        engine.addDataSource("default", client);
        return engine;
    }

    /**
     * 容器关闭时注销客户端登记，避免 SPI 引擎继续查一个已关闭的内存导出器
     *
     * @throws Exception 关闭异常
     */
    @Override
    public void destroy() throws Exception {
        OpenTelemetryClientHolder.unregister(null);
    }
}
