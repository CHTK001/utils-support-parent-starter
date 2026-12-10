package com.chua.opentelemetry.support.otlp;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;

/**
 * OTLP/HTTP JSON Span 导出器。
 * <p>
 * 这是本仓库唯一的 OTLP 外发实现：把 {@link SpanData} 按 OTLP/JSON 序列化后 POST 到
 * {@code <endpoint>/v1/traces}。用 JDK {@link HttpClient} 发送，不引入官方
 * {@code opentelemetry-exporter-otlp} 及其 sender 依赖（离线仓缺件）。
 * </p>
 * <h3>失败语义</h3>
 * <p>
 * 导出失败只记录并返回失败结果，绝不向上抛异常：观测链路不能把宿主业务带崩。
 * {@link #export} 是同步调用，调用方应通过 SDK 的 {@code BatchSpanProcessor}
 * 使用（{@link OtlpExporters#processor} 已封装），避免阻塞业务线程。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class OtlpSpanExporter implements SpanExporter {

    /**
     * 导出设置
     */
    private final OtlpSetting setting;

    /**
     * HTTP 客户端（HTTP/1.1，与多数 Collector 的兼容性最好）
     */
    private final HttpClient httpClient;

    /**
     * 关闭标记
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 创建导出器
     *
     * @param setting 设置
     */
    public OtlpSpanExporter(OtlpSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("OtlpSetting 不能为 null");
        }
        setting.validate();
        this.setting = setting;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(setting.timeoutMs()))
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * 当前导出设置
     *
     * @return 设置
     */
    public OtlpSetting setting() {
        return setting;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        if (closed.get()) {
            return CompletableResultCode.ofFailure();
        }
        if (spans == null || spans.isEmpty()) {
            return CompletableResultCode.ofSuccess();
        }
        CompletableResultCode result = new CompletableResultCode();
        try {
            byte[] body = OtlpJsonSerializer.serialize(spans);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(setting.tracesEndpoint()))
                    .timeout(Duration.ofMillis(setting.timeoutMs()))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(compress(body)));
            for (Map.Entry<String, String> header : setting.resolvedHeaders().entrySet()) {
                builder.header(header.getKey(), header.getValue());
            }
            if (setting.gzip()) {
                builder.header("Content-Encoding", "gzip");
            }
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                result.succeed();
            } else {
                log.warn("[OTLP] 导出失败 status={} endpoint={} body={}", status,
                        setting.tracesEndpoint(), truncate(response.body()));
                result.fail();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[OTLP] 导出被中断: {}", e.getMessage());
            result.failExceptionally(e);
        } catch (Throwable e) {
            log.warn("[OTLP] 导出异常 endpoint={}: {}", setting.tracesEndpoint(), e.toString());
            result.failExceptionally(e);
        }
        return result;
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        if (closed.compareAndSet(false, true)) {
            // JDK HttpClient 在 JDK 21+ 才提供 close()，这里只置标记
            return CompletableResultCode.ofSuccess();
        }
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public void close() {
        shutdown().join(5, TimeUnit.SECONDS);
    }

    /**
     * 是否已关闭
     *
     * @return 已关闭返回 true
     */
    public boolean isClosed() {
        return closed.get();
    }

    /**
     * 按设置决定是否 gzip
     *
     * @param body 原始报文
     * @return 压缩后或原始报文
     * @throws java.io.IOException 压缩失败
     */
    private byte[] compress(byte[] body) throws java.io.IOException {
        if (!setting.gzip()) {
            return body;
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(body.length / 2 + 64);
        try (GZIPOutputStream gzip = new GZIPOutputStream(output)) {
            gzip.write(body);
        }
        return output.toByteArray();
    }

    /**
     * 截断日志正文
     *
     * @param text 正文
     * @return 截断结果
     */
    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 512 ? text : text.substring(0, 512) + "...";
    }
}
