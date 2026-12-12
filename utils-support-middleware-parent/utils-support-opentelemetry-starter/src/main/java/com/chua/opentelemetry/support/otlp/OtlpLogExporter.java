package com.chua.opentelemetry.support.otlp;

import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.transfer.HttpTransferConnector;
import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.GZIPOutputStream;

/**
 * OTLP/HTTP JSON 日志导出器（{@code /v1/logs}）。
 *
 * <p>与 {@link OtlpSpanExporter} 同构：复用同一个 {@link OtlpSetting} 的端点/认证/压缩/连接器配置，
 * 只是信号路径换成 {@code /v1/logs}。这样日志与链路落在同一个接收端，后端才能按 {@code traceId}
 * 把两边关联起来——只在两处各配一套端点，迟早会指到不同后端。</p>
 *
 * <p><b>失败语义</b>：导出失败只记日志并返回 false，绝不向上抛——观测链路不能把宿主业务带崩。
 * 调用方应在独立线程里调用（{@link OtlpLogBridge} 已用单线程队列封装）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class OtlpLogExporter {

    /**
     * logs 信号路径
     */
    private static final String LOGS_PATH = "/v1/logs";

    /**
     * 导出设置
     */
    private final OtlpSetting setting;

    /**
     * 目标基址（不含 {@code /v1/logs}）
     */
    private final String baseUrl;

    /**
     * 传输连接器
     */
    private final TransferConnector connector;

    /**
     * 实际使用的连接器名（与 {@code OtlpSpanExporter} 同口径）：
     * 配置名命中时为配置名，未命中/加载失败回落时为 {@code http}，
     * 不能在 {@link #connectorName()} 里直接回配置名。
     */
    private final String resolvedConnectorName;

    /**
     * 关闭标记
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 成功导出条数（按日志条计数）
     */
    private final LongAdder exported = new LongAdder();

    /**
     * 失败丢弃条数（按日志条计数；整批失败时整批计入）
     */
    private final LongAdder dropped = new LongAdder();

    /**
     * gzip 压缩失败回落明文次数
     */
    private final LongAdder gzipFallback = new LongAdder();

    /**
     * 创建导出器。
     *
     * @param setting 设置
     */
    public OtlpLogExporter(OtlpSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("OtlpSetting 不能为 null");
        }
        setting.validate();
        this.setting = setting;
        String logsEndpoint = setting.logsEndpoint();
        this.baseUrl = logsEndpoint.substring(0, logsEndpoint.length() - LOGS_PATH.length());
        ConnectorResolution resolution = resolve(setting.connector());
        this.connector = resolution.connector();
        this.resolvedConnectorName = resolution.name();
    }

    /**
     * 当前设置。
     *
     * @return 设置
     */
    public OtlpSetting setting() {
        return setting;
    }

    /**
     * 同步导出一批日志。
     *
     * @param logs 日志
     * @return 成功返回 true；失败/关闭返回 false（不抛异常）
     */
    public boolean export(Collection<OtlpLogData> logs) {
        if (closed.get() || logs == null || logs.isEmpty()) {
            return false;
        }
        int count = logs.size();
        try {
            byte[] raw = OtlpLogSerializer.serialize(logs);
            byte[] body = raw;
            boolean gzipped = false;
            if (setting.gzip()) {
                try {
                    body = compress(raw);
                    gzipped = true;
                } catch (Throwable e) {
                    log.warn("[OTLP] 日志 gzip 压缩失败回落明文 endpoint={}: {}", setting.logsEndpoint(), e.toString());
                    gzipFallback.increment();
                    body = raw;
                }
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("uri", LOGS_PATH);
            metadata.put("method", HttpMethod.POST.name());
            metadata.put("contentType", "application/json");
            Map<String, String> headers = new LinkedHashMap<>(setting.resolvedHeaders());
            headers.remove("Content-Type");
            if (gzipped) {
                headers.put("Content-Encoding", "gzip");
            }
            if (!headers.isEmpty()) {
                metadata.put("headers", headers);
            }
            TransferFrame response = connector
                    .transferOnce(new TransferContext("otlp-log", baseUrl, Map.of()),
                            new TransferFrame(TransferFrame.Type.REQUEST, body, metadata))
                    .block(Duration.ofMillis(setting.timeoutMs()));
            if (response == null) {
                log.warn("[OTLP] 日志导出无响应 endpoint={}", setting.logsEndpoint());
                dropped.add(count);
                return false;
            }
            Object status = response.metadata().get("status");
            boolean ok = status instanceof Number number && number.intValue() >= 200 && number.intValue() < 300;
            if (ok) {
                exported.add(count);
            } else {
                log.warn("[OTLP] 日志导出失败 status={} endpoint={}", status, setting.logsEndpoint());
                dropped.add(count);
            }
            return ok;
        } catch (Throwable e) {
            log.warn("[OTLP] 日志导出异常 endpoint={}: {}", setting.logsEndpoint(), e.toString());
            dropped.add(count);
            return false;
        }
    }

    /**
     * 成功导出条数（按日志条计数）。
     *
     * @return 条数
     */
    public long exportedCount() {
        return exported.sum();
    }

    /**
     * 失败丢弃条数（按日志条计数）。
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
     * 实际使用的连接器名。
     *
     * @return 连接器名
     */
    public String connectorName() {
        return resolvedConnectorName;
    }

    /**
     * 关闭导出器。
     */
    public void close() {
        closed.set(true);
    }

    /**
     * 是否已关闭。
     *
     * @return 关闭返回 true
     */
    public boolean isClosed() {
        return closed.get();
    }

    /**
     * 解析结果（连接器实例 + 实际使用的名字，与 {@code OtlpSpanExporter} 同口径）。
     */
    private record ConnectorResolution(TransferConnector connector, String name) {
    }

    /**
     * 解析连接器；未注册时回落原始 HTTP 转发。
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
                log.warn("[OTLP] 未找到日志转换连接器 {}，回落 http", name);
            } catch (Throwable e) {
                log.warn("[OTLP] 加载日志连接器 {} 失败，回落 http: {}", name, e.toString());
            }
        }
        return new ConnectorResolution(new HttpTransferConnector(), "http");
    }

    /**
     * 按设置压缩。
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
}
