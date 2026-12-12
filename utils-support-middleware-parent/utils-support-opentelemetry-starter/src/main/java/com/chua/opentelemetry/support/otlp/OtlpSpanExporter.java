package com.chua.opentelemetry.support.otlp;

import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.transfer.HttpTransferConnector;
import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.GZIPOutputStream;

/**
 * OTLP/HTTP JSON Span 导出器。
 * <p>
 * 这是本仓库的 OTLP 外发实现：把 {@link SpanData} 按 OTLP/JSON 序列化后，交给
 * {@link TransferConnector} 转发到 {@code <endpoint>/v1/traces}。用连接器而不是自带
 * HTTP 客户端，是为了让「旧版本兼容转换」插入同一链路：
 * </p>
 * <ul>
 *   <li>{@code http}（默认）：原样转发，标准 OTLP/HTTP JSON；</li>
 *   <li>{@code skywalking-11.0}：把十六进制 ID 改写为 base64，绕开 11.0.x 的 JSON ID 缺陷；</li>
 *   <li>{@code skywalking-10}：转成 Zipkin v2 JSON，投递 SkyWalking 的 Zipkin 接收端。</li>
 * </ul>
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
     * traces 信号路径
     */
    private static final String TRACES_PATH = "/v1/traces";

    /**
     * 导出设置
     */
    private final OtlpSetting setting;

    /**
     * 目标基址（不含 {@code /v1/traces}）
     */
    private final String baseUrl;

    /**
     * 传输连接器
     */
    private final TransferConnector connector;

    /**
     * 实际使用的连接器名：配置名命中时为配置名，未命中/加载失败回落时为 {@code http}。
     * <p>不能在 {@link #connectorName()} 里直接回 config 名——拼错一个字母时
     * 连接器已回落 http、状态回显却仍报拼错的名字，排障会被误导。</p>
     */
    private final String resolvedConnectorName;

    /**
     * 关闭标记
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 成功导出条数（按 Span 计数，与 {@code OtlpLogBridge.exportedCount()} 同口径：日志条数）
     */
    private final LongAdder exported = new LongAdder();

    /**
     * 失败丢弃条数（按 Span 计数；整批失败时整批计入）
     */
    private final LongAdder dropped = new LongAdder();

    /**
     * gzip 压缩失败回落明文次数
     */
    private final LongAdder gzipFallback = new LongAdder();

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
        String tracesEndpoint = setting.tracesEndpoint();
        this.baseUrl = tracesEndpoint.substring(0, tracesEndpoint.length() - TRACES_PATH.length());
        ConnectorResolution resolution = resolve(setting.connector());
        this.connector = resolution.connector();
        this.resolvedConnectorName = resolution.name();
    }

    /**
     * 当前导出设置
     *
     * @return 设置
     */
    public OtlpSetting setting() {
        return setting;
    }

    /**
     * 当前传输连接器
     *
     * @return 连接器
     */
    public TransferConnector connector() {
        return connector;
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
        int count = spans.size();
        try {
            byte[] raw = OtlpJsonSerializer.serialize(spans);
            byte[] body = raw;
            boolean gzipped = false;
            if (setting.gzip()) {
                try {
                    body = compress(raw);
                    gzipped = true;
                } catch (Throwable e) {
                    // 压缩失败回落明文：整批丢弃更糟，回落一次并计数，后续仍走正常发送。
                    log.warn("[OTLP] gzip 压缩失败回落明文 endpoint={}: {}", setting.tracesEndpoint(), e.toString());
                    gzipFallback.increment();
                    body = raw;
                }
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("uri", TRACES_PATH);
            metadata.put("method", HttpMethod.POST.name());
            metadata.put("contentType", "application/json");
            Map<String, String> headers = new LinkedHashMap<>(setting.resolvedHeaders());
            // 内容类型由连接器按 metadata 统一设置，避免重复头
            headers.remove("Content-Type");
            if (gzipped) {
                headers.put("Content-Encoding", "gzip");
            }
            if (!headers.isEmpty()) {
                metadata.put("headers", headers);
            }
            TransferContext context = new TransferContext("otlp", baseUrl, Map.of());
            TransferFrame response = connector
                    .transferOnce(context, new TransferFrame(TransferFrame.Type.REQUEST, body, metadata))
                    .block(Duration.ofMillis(setting.timeoutMs()));
            if (response == null) {
                log.warn("[OTLP] 导出无响应 endpoint={}", setting.tracesEndpoint());
                dropped.add(count);
                result.fail();
            } else if (isSuccess(response.metadata().get("status"))) {
                exported.add(count);
                result.succeed();
            } else {
                log.warn("[OTLP] 导出失败 status={} endpoint={} body={}",
                        response.metadata().get("status"), setting.tracesEndpoint(),
                        truncate(response.payload()));
                dropped.add(count);
                result.fail();
            }
        } catch (Throwable e) {
            log.warn("[OTLP] 导出异常 endpoint={}: {}", setting.tracesEndpoint(), e.toString());
            dropped.add(count);
            result.failExceptionally(e);
        }
        return result;
    }

    /**
     * 成功导出条数（按 Span 计数）。
     *
     * @return 条数
     */
    public long exportedCount() {
        return exported.sum();
    }

    /**
     * 失败丢弃条数（按 Span 计数）。
     *
     * @return 条数
     */
    public long droppedCount() {
        return dropped.sum();
    }

    /**
     * gzip 压缩失败回落明文次数。
     *
     * @return 次数
     */
    public long gzipFallbackCount() {
        return gzipFallback.sum();
    }

    /**
     * 实际使用的连接器名（配置名或回落后的 http），便于状态回显与拼写排查。
     *
     * @return 连接器名
     */
    public String connectorName() {
        return resolvedConnectorName;
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        if (closed.compareAndSet(false, true)) {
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
     * 解析结果（连接器实例 + 实际使用的名字）。
     * <p>拼错的名字回落 {@code http} 时 {@code name} 必须是 {@code http} 本身，
     * 不能回配置名——否则 {@link #connectorName()} 会报一个并不存在的连接器。</p>
     */
    private record ConnectorResolution(TransferConnector connector, String name) {
    }

    /**
     * 解析连接器；名字未注册时回落原始 HTTP 转发
     *
     * @param name SPI 名
     * @return 解析结果（实例 + 实际使用的名字）
     */
    private static ConnectorResolution resolve(String name) {
        if (StringUtils.isNotBlank(name) && !"http".equalsIgnoreCase(name)) {
            try {
                TransferConnector found = ServiceProvider.of(TransferConnector.class).getExtension(name);
                if (found != null) {
                    return new ConnectorResolution(found, name);
                }
                log.warn("[OTLP] 未找到转换连接器 {}，回落 http 原样转发", name);
            } catch (Throwable e) {
                log.warn("[OTLP] 加载转换连接器 {} 失败，回落 http: {}", name, e.toString());
            }
        }
        return new ConnectorResolution(new HttpTransferConnector(), "http");
    }

    /**
     * 判断响应是否成功
     *
     * @param status 状态对象
     * @return 2xx 返回 true
     */
    private static boolean isSuccess(Object status) {
        if (status instanceof Number number) {
            int code = number.intValue();
            return code >= 200 && code < 300;
        }
        return false;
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
     * @param payload 响应载荷
     * @return 截断结果
     */
    private static String truncate(Object payload) {
        if (!(payload instanceof byte[] bytes) || bytes.length == 0) {
            return "";
        }
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        return text.length() <= 512 ? text : text.substring(0, 512) + "...";
    }
}
