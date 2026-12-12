package com.chua.opentelemetry.support.client;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.condition.Precondition;
import com.chua.runtime.protocol.Span;
import com.chua.runtime.protocol.SpanEvent;
import com.chua.runtime.protocol.StatusCode;
import com.chua.runtime.protocol.Trace;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import com.chua.common.support.utils.StringUtils;

/**
 * OpenTelemetry 客户端
 * <p>
 * 封装 {@link io.opentelemetry.sdk.OpenTelemetrySdk} 的生命周期：
 * 未指定传输 {@link SpanExporter} 时，默认使用 {@link InMemorySpanExporter}
 * 把 Span 缓存到内存，再提供 {@link #traces()} / {@link #spans()} / {@link #spansByTraceId(String)} /
 * {@link #trace(String)} 作为轻量查询入口。
 * <p>
 * 关闭后的客户端拒绝再次创建 Span 或查询（查询返回空列表），关闭方法幂等。
 * </p>
 *
 * @author CH
 * @since 4.0.0.50
 */
@Slf4j
public class OpenTelemetryClient implements AutoCloseable {

    /**
     * 默认服务名
     */
    private static final String DEFAULT_SERVICE_NAME = "unknown-service";

    /**
     * 默认采样器：始终开启
     */
    private static final Sampler DEFAULT_SAMPLER = Sampler.alwaysOn();

    /**
     * 客户端创建器
     */
    private final String serviceName;

    /**
     * OTLP 地址（传输期有效, 默认内存导出器时不生效）
     */
    private final String endpoint;

    /**
     * 完整 OTLP 设置（端点/认证/压缩/连接器）；未通过 {@code setting(...)} 传入时为 null，
     * 此时日志桥只拿到裸端点。供 {@link #getEndpoint()} 回显与日志桥共用同一份设置。
     */
    private final com.chua.opentelemetry.support.otlp.OtlpSetting otlpSetting;

    /**
     * OpenTelemetry SDK 实例
     */
    private final io.opentelemetry.api.OpenTelemetry openTelemetry;

    /**
     * 跟踪提供者, 关闭后无法创建 Span
     */
    private final SdkTracerProvider tracerProvider;

    /**
     * 内存导出器, 未指定传输导出器时具有值
     */
    private final InMemorySpanExporter spanExporter;

    /**
     * 跟踪器, 用于创建 Span 的快捷访问
     */
    private final Tracer tracer;

    /**
     * 关闭标记, 关闭后向外暴露的空列表与 {@link #ensureOpen()} 守卫共享
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 创建客户端的构建器
     *
     * @return 构建器
     */
    public static OpenTelemetryClientBuilder builder() {
        return new OpenTelemetryClientBuilder();
    }

    /**
     * 获取服务名称
     *
     * @return 服务名
     */
    public String getServiceName() {
        return serviceName;
    }

    /**
     * 获取 OTLP 地址
     *
     * @return 地址, 本地查询模式下为空
     */
    public String getEndpoint() {
        return endpoint;
    }

    /**
     * 完整 OTLP 设置（端点/认证/连接器齐全）；未通过 {@code setting(...)} 传入时为 null。
     *
     * @return 设置或 null
     */
    public com.chua.opentelemetry.support.otlp.OtlpSetting getOtlpSetting() {
        return otlpSetting;
    }

    /**
     * Span 是否只进本进程内存（可本地查询）。
     * <p>
     * 构建时指定了 {@code spanProcessor}（OTLP 批量导出）或外部 {@code spanExporter}
     * 即为传输模式：Span 已离进程，本地 {@link #spans()}/{@link #traces()} 恒为空，
     * 调用方据此区分「本地无数据（未采样）」与「已外发、去接收端查」。
     * </p>
     *
     * @return 仍在本地内存可查返回 true；已外发返回 false
     */
    public boolean locallyQueryable() {
        return spanExporter != null && !closed.get();
    }

    /**
     * 获取 OpenTelemetry SDK 实例
     *
     * @return OpenTelemetry 实例
     */
    public io.opentelemetry.api.OpenTelemetry getOpenTelemetry() {
        return openTelemetry;
    }

    /**
     * 获取 SDK 跟踪提供者
     *
     * @return 跟踪提供者
     */
    public SdkTracerProvider tracerProvider() {
        ensureOpen();
        return tracerProvider;
    }

    /**
     * 获取 Tracer, 用于 {@link io.opentelemetry.api.trace.Span} 级别的使用
     *
     * @return Tracer
     */
    public Tracer tracer() {
        ensureOpen();
        return tracer;
    }

    /**
     * 查询全部 Trace
     *
     * @return Trace 列表
     */
    public List<Trace> traces() {
        if (closed.get()) {
            return List.of();
        }
        List<SpanData> data = finishedSpans();
        if (data.isEmpty()) {
            return List.of();
        }
        return toTraces(data);
    }

    /**
     * 查询全部 Span
     *
     * @return Span 列表
     */
    public List<Span> spans() {
        if (closed.get()) {
            return List.of();
        }
        return toSpans(finishedSpans());
    }

    /**
     * 查询指定名称的 Span
     *
     * @param name Span 名称
     * @return Span 列表
     */
    public List<Span> spans(String name) {
        if (closed.get()) {
            return List.of();
        }
        return spans().stream()
                .filter(span -> span.getName().equals(name))
                .collect(Collectors.toList());
    }

    /**
     * 查询指定 Trace 的 Span
     *
     * @param traceId traceId
     * @return Span 列表
     */
    public List<Span> spansByTraceId(String traceId) {
        if (closed.get()) {
            return List.of();
        }
        return spans().stream()
                .filter(span -> span.getTraceId().equals(traceId))
                .collect(Collectors.toList());
    }

    /**
     * 查询指定 Trace
     *
     * @param traceId traceId
     * @return Trace
     */
    public Trace trace(String traceId) {
        if (closed.get()) {
            return null;
        }
        return traces().stream()
                .filter(t -> t.getTraceId().equals(traceId))
                .findFirst()
                .orElse(null);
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
     * 创建 Span, 仅用于快速附属接入, 复杂使用请使用 {@link #tracer()}
     *
     * @param name Span 名称
     * @return Span 实例
     */
    public io.opentelemetry.api.trace.Span startSpan(String name) {
        ensureOpen();
        return spanBuilder(name).startSpan();
    }

    /**
     * 创建 Span, 仅用于快速附属接入, 复杂使用请使用 {@link #tracer()}
     *
     * @param name Span 名称
     * @param kind 跨度类型
     * @return Span 实例
     */
    public io.opentelemetry.api.trace.Span startSpan(String name, SpanKind kind) {
        ensureOpen();
        return spanBuilder(name).setSpanKind(kind).startSpan();
    }

    /**
     * 创建并挂入当前线程上下文的 Span（scoped）。
     * <p>返回的 {@link io.opentelemetry.context.Scope} 必须 {@code try-with-resources} 关闭
     * （只关作用域、不结束 Span）；Span 本身仍需手动 {@code end()}。</p>
     * <p>未传入父上下文时以当前线程上下文为父（{@code Context.current()}）；
     * 入口埋点应传入从 {@code traceparent} 提取的远端上下文。</p>
     *
     * @param name      Span 名称
     * @param kind      跨度类型
     * @param parentCtx 父上下文，可为 null（取当前线程上下文）
     * @return 已挂当前线程的 Span 作用域；关闭作用域后 Span 仍需调用方 {@code end()}
     */
    public io.opentelemetry.context.Scope scopeSpan(String name, SpanKind kind,
                                                   io.opentelemetry.context.Context parentCtx) {
        return startScopedSpan(name, kind, parentCtx).makeCurrent();
    }

    /**
     * 创建并挂入上下文的 Span（scoped）：返回值需 {@code try-with-resources} 关闭作用域，
     * 或在结束时参照 {@link io.opentelemetry.api.trace.Span} 手动结束。
     * <p>未传入父上下文时以当前线程上下文为父（{@code Context.current()}）；
     * 入口埋点应传入从 {@code traceparent} 提取的远端上下文。</p>
     * <p>本方法只建 Span、不挂作用域；需要作用域语法请用 {@link #scopeSpan}，
     * 避免「建了 Span 忘了 makeCurrent」导致日志抓不到链路。</p>
     *
     * @param name       Span 名称
     * @param kind       跨度类型
     * @param parentCtx  父上下文，可为 null（取当前线程上下文）
     * @return Span 实例；调用方负责 {@code makeCurrent()} 的作用域或手动 {@code end()}
     */
    public io.opentelemetry.api.trace.Span startScopedSpan(String name, SpanKind kind,
                                                         io.opentelemetry.context.Context parentCtx) {
        ensureOpen();
        io.opentelemetry.context.Context parent = parentCtx == null ? io.opentelemetry.context.Context.current() : parentCtx;
        return spanBuilder(name).setSpanKind(kind).setParent(parent).startSpan();
    }

    /**
     * 关闭客户端, 释放内部 {@link SdkTracerProvider} 与 {@link InMemorySpanExporter}
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        // 日志收敛是进程内单例、多客户端共享（见 OtlpLogBridge.install 的引用计数）：
        // 本客户端关闭只释放一次引用，归零才真正停桥，避免先关的客户端把后建者正在用的桥拆掉。
        Precondition.tryRun(com.chua.opentelemetry.support.otlp.OtlpLogBridge::release)
                .orElse(e -> log.warn("[OpenTelemetry] 释放日志收敛引用失败: {}", e.getMessage()));
        Precondition.tryRun(() -> tracerProvider.shutdown().join(5, TimeUnit.SECONDS))
                .orElse(e -> log.warn("OpenTelemetryClient 关闭 tracerProvider 失败: {}", e.getMessage()));
        if (spanExporter != null) {
            Precondition.tryRun(() -> spanExporter.shutdown().join(5, TimeUnit.SECONDS))
                    .orElse(e -> log.warn("OpenTelemetryClient 关闭 spanExporter 失败: {}", e.getMessage()));
        }
    }

    /**
     * 关闭后调用守卫
     */
    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("OpenTelemetryClient 已关闭, 不可再创建 Span 或查询");
        }
    }

    /**
     * 下发全部已结束的 Span 到内存导出器并返回快照
     *
     * @return SpanData 快照
     */
    private List<SpanData> finishedSpans() {
        if (spanExporter == null) {
            return List.of();
        }
        CompletableResultCode flush = tracerProvider.forceFlush();
        if (flush != null) {
            try {
                flush.join(5, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
                // 超时或内部异常不阻断查询
            }
        }
        return Wraps.list(spanExporter.getFinishedSpanItems());
    }

    /**
     * 按 traceId 分组拼装 Trace
     *
     * @param data SpanData 集
     * @return Trace 列表
     */
    private List<Trace> toTraces(List<SpanData> data) {
        Map<String, List<Span>> grouped = Wraps.<String, List<Span>>map();
        for (SpanData datum : data) {
            grouped.computeIfAbsent(datum.getTraceId(), k -> Wraps.list()).add(toSpan(datum));
        }
        var traces = new ArrayList<Trace>();
        for (Map.Entry<String, List<Span>> entry : grouped.entrySet()) {
            traces.add(toTrace(entry.getKey(), entry.getValue()));
        }
        return traces;
    }

    /**
     * 全部 SpanData 转换
     *
     * @param data SpanData 集
     * @return Span 列表
     */
    private List<Span> toSpans(List<SpanData> data) {
        if (data == null) {
            return List.of();
        }
        return data.stream().map(this::toSpan).collect(Collectors.toList());
    }

    /**
     * SpanData 转协议 Span
     *
     * @param data SpanData
     * @return 协议 Span
     */
    private Span toSpan(SpanData data) {
        Span.SpanBuilder builder = Span.builder();
        builder.traceId(data.getTraceId());
        builder.spanId(data.getSpanId());
        builder.parentSpanId(data.getParentSpanId());
        builder.name(data.getName());
        attributes(data.getAttributes(), (key, value) -> {
            switch (key) {
                case "class":
                    builder.className(String.valueOf(value));
                    break;
                case "method":
                    builder.methodName(String.valueOf(value));
                    break;
                case "descriptor":
                    builder.descriptor(String.valueOf(value));
                    break;
                case "message":
                    builder.message(String.valueOf(value));
                    break;
                case "error.type":
                    builder.errorType(String.valueOf(value));
                    break;
                case "error.message":
                    builder.errorMessage(String.valueOf(value));
                    break;
                default:
                    // 未使用的属性不参与协议模型
                    break;
            }
        });
        builder.startTime(data.getStartEpochNanos() / 1_000_000L);
        builder.endTime(data.getEndEpochNanos() / 1_000_000L);
        builder.duration(data.getEndEpochNanos() - data.getStartEpochNanos());
        StatusData status = data.getStatus();
        if (status != null) {
            builder.status(statusToCode(status));
        }
        List<SpanEvent> events = toEvents(data);
        if (!events.isEmpty()) {
            builder.events(events);
        }
        return builder.build();
    }

    /**
     * 属性集合映射
     *
     * @param attributes 属性
     * @param visitor    遍历时处理
     */
    private static void attributes(Attributes attributes, BiConsumer<String, Object> visitor) {
        if (attributes == null || attributes.isEmpty()) {
            return;
        }
        attributes.forEach((key, value) -> visitor.accept(key.getKey(), value));
    }

    /**
     * 状态码转换
     *
     * @param status OTel 状态
     * @return 协议 StatusCode
     */
    private static StatusCode statusToCode(StatusData status) {
        io.opentelemetry.api.trace.StatusCode code = status.getStatusCode();
        switch (code) {
            case OK:
                return StatusCode.OK;
            case ERROR:
                return StatusCode.ERROR;
            default:
                return StatusCode.UNSET;
        }
    }

    /**
     * 事件转换
     *
     * @param data SpanData
     * @return 协议事件
     */
    private static List<SpanEvent> toEvents(SpanData data) {
        List<SpanEvent> events = Wraps.list();
        List<EventData> otelEvents = data.getEvents();
        if (otelEvents == null) {
            return events;
        }
        for (EventData otelEvent : otelEvents) {
            events.add(SpanEvent.builder()
                    .eventName(otelEvent.getName())
                    .timestamp(otelEvent.getEpochNanos() / 1_000_000L)
                    .attributes(toMap(otelEvent.getAttributes()))
                    .build());
        }
        return events;
    }

    /**
     * 属性映射转换
     *
     * @param attributes 属性
     * @return Map 地图
     */
    private static Map<String, String> toMap(Attributes attributes) {
        Map<String, String> map = Wraps.map();
        if (attributes == null || attributes.isEmpty()) {
            return map;
        }
        attributes.forEach((key, value) -> map.put(key.getKey(), String.valueOf(value)));
        return map;
    }

    /**
     * 判断 Span 是否一条 Trace 的根 Span
     * <p>
     * 根 Span 没有父 Span: {@code parentSpanId} 为 null 或空串;
     * OTel SDK 在 {@link SpanData} 里对根 Span 记的父 SpanId 固定为 16 个 0
     * （{@code 0000000000000000}）, 也视作没有父 Span.
     *
     * @param parentSpanId 父 SpanId
     * @return 根 Span 返回 true
     */
    private static boolean isRootSpanId(String parentSpanId) {
        if (StringUtils.isEmpty(parentSpanId)) {
            return true;
        }
        for (int i = 0; i < parentSpanId.length(); i++) {
            if (parentSpanId.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }

    /**
     * Trace 拼装
     *
     * @param traceId traceId
     * @param spans   Span 列表
     * @return Trace
     */
    private static Trace toTrace(String traceId, List<Span> spans) {
        Trace.TraceBuilder builder = Trace.builder();
        builder.traceId(traceId);
        if (spans.isEmpty()) {
            builder.finished(true);
            return builder.build();
        }
        List<Span> sorted = spans.stream()
                .sorted(java.util.Comparator.comparingLong(Span::getStartTime))
                .collect(Collectors.toList());
        builder.spans(sorted);
        Span root = null;
        for (Span span : sorted) {
            if (isRootSpanId(span.getParentSpanId())) {
                root = span;
                break;
            }
        }
        builder.root(root);
        long start = Long.MAX_VALUE;
        long end = Long.MIN_VALUE;
        for (Span span : sorted) {
            start = Math.min(start, span.getStartTime());
            end = Math.max(end, span.getEndTime());
        }
        builder.startTime(start);
        builder.endTime(end);
        builder.finished(true);
        return builder.build();
    }

    /**
     * 创建 Span 的快捷包装
     *
     * @param name Span 名称
     * @return SpanBuilder
     */
    private SpanBuilder spanBuilder(String name) {
        return tracer.spanBuilder(name);
    }

    /**
     * 停止 Span
     *
     * @param span Span 实例
     */
    protected void endSpan(io.opentelemetry.api.trace.Span span) {
        Precondition.tryRun(span::end).orElse(e -> log.warn("Span 停止失败: {}", e.getMessage()));
    }

    /**
     * 客户端构建器
     */
    public static class OpenTelemetryClientBuilder {

        private String serviceName = DEFAULT_SERVICE_NAME;
        private String endpoint;
        private com.chua.opentelemetry.support.otlp.OtlpSetting setting;
        private Attributes attributes;
        private AttributesBuilder attributeBuilder;
        private Resource resource = Resource.getDefault();
        private Sampler sampler = DEFAULT_SAMPLER;
        private SpanLimits spanLimits = SpanLimits.getDefault();
        private SpanExporter spanExporter;
        private SpanProcessor spanProcessor;

        /**
         * 设置服务名
         *
         * @param serviceName 服务名
         * @return this
         */
        public OpenTelemetryClientBuilder serviceName(String serviceName) {
            this.serviceName = serviceName;
            return this;
        }

        /**
         * 设置 OTLP 接收机地址
         *
         * @param endpoint 地址
         * @return this
         */
        public OpenTelemetryClientBuilder endpoint(String endpoint) {
            this.endpoint = endpoint;
            return this;
        }

        /**
         * 设置完整 OTLP 设置（端点/认证/压缩/连接器齐全）。
         * <p>与 {@link #endpoint(String)} 的区别：本方法把整份设置透传给日志桥，
         * 保证 Span 与日志共用同一端点、同一认证、同一连接器；
         * 只调 {@code endpoint(...)} 时日志桥只能拿到裸端点（无凭据、默认连接器）。</p>
         * <p>同时记录端点字符串供 {@code status()} 回显，故应与 {@code spanProcessor}/{@code spanExporter}
         * 配合使用（处理器由 {@code OtlpExporters.create(setting)} 组装）。</p>
         *
         * @param setting 完整设置，可为 null（等价未设置）
         * @return this
         */
        public OpenTelemetryClientBuilder setting(com.chua.opentelemetry.support.otlp.OtlpSetting setting) {
            this.setting = setting;
            if (setting != null && StringUtils.isNotBlank(setting.endpoint())) {
                this.endpoint = setting.endpoint();
            }
            return this;
        }

        /**
         * 设置资源, 优先于 {@link #resource(Resource)}
         *
         * @param attributes 属性
         * @return this
         */
        public OpenTelemetryClientBuilder attributes(Attributes attributes) {
            this.attributes = attributes;
            return this;
        }

        /**
         * 设置单条属性
         *
         * @param key   属性键
         * @param value 属性值
         * @return this
         */
        public OpenTelemetryClientBuilder attribute(String key, String value) {
            attributeBuilder = Precondition.ifNotNull(attributeBuilder).ifTrueGet(ab -> ab)
                    .orElse(() -> Attributes.builder());
            attributeBuilder.put(key, value);
            return this;
        }

        /**
         * 设置资源
         *
         * @param resource 资源
         * @return this
         */
        public OpenTelemetryClientBuilder resource(Resource resource) {
            this.resource = resource;
            return this;
        }

        /**
         * 设置采样器
         *
         * @param sampler 采样器
         * @return this
         */
        public OpenTelemetryClientBuilder sampler(Sampler sampler) {
            this.sampler = sampler;
            return this;
        }

        /**
         * 设置传输导出器
         *
         * @param spanExporter 导出器
         * @return this
         */
        public OpenTelemetryClientBuilder spanExporter(SpanExporter spanExporter) {
            this.spanExporter = spanExporter;
            return this;
        }

        /**
         * 设置已组装好的处理器（如 OTLP 的 BatchSpanProcessor），优先级高于 {@link #spanExporter}
         *
         * @param spanProcessor 处理器
         * @return this
         */
        public OpenTelemetryClientBuilder spanProcessor(SpanProcessor spanProcessor) {
            this.spanProcessor = spanProcessor;
            return this;
        }

        /**
         * 设置 Span 限制
         *
         * @param spanLimits Span 限制
         * @return this
         */
        public OpenTelemetryClientBuilder spanLimits(SpanLimits spanLimits) {
            this.spanLimits = spanLimits;
            return this;
        }

        /**
         * 构建客户端
         *
         * @return OpenTelemetryClient
         */
        public OpenTelemetryClient build() {
            return new OpenTelemetryClient(this);
        }
    }

    private OpenTelemetryClient(OpenTelemetryClientBuilder builder) {
        this.serviceName = builder.serviceName;
        this.otlpSetting = builder.setting;
        // endpoint 优先取完整设置的端点（spanProcessor 场景下 builder.endpoint 常为空，
        // 只存 builder.endpoint 会让 status()/日志桥都拿不到真实外发地址）。
        this.endpoint = builder.setting != null && StringUtils.isNotBlank(builder.setting.endpoint())
                ? builder.setting.endpoint() : builder.endpoint;
        SdkTracerProviderBuilder providerBuilder = SdkTracerProvider.builder()
                .setResource(builder.resource)
                .setSampler(builder.sampler)
                .setSpanLimits(builder.spanLimits);
        if (builder.attributes != null) {
            providerBuilder.setResource(builder.resource.toBuilder().putAll(builder.attributes).build());
        }
        if (builder.spanProcessor != null) {
            // 已组装的处理器（OTLP 批量导出）：进入传输模式，不保留内存导出器
            this.spanExporter = null;
            providerBuilder.addSpanProcessor(builder.spanProcessor);
        } else if (builder.spanExporter != null) {
            // 传输模式: 使用外部导出器
            this.spanExporter = null;
            providerBuilder.addSpanProcessor(SimpleSpanProcessor.create(builder.spanExporter));
        } else {
            // 本地查询模式: 使用内存导出器
            this.spanExporter = InMemorySpanExporter.create();
            providerBuilder.addSpanProcessor(SimpleSpanProcessor.create(this.spanExporter));
        }
        this.tracerProvider = providerBuilder.build();
        this.openTelemetry = io.opentelemetry.sdk.OpenTelemetrySdk.builder()
                .setTracerProvider(this.tracerProvider)
                .build();
        this.tracer = this.openTelemetry.getTracer(this.serviceName);
        // 日志收敛：与 Span 共用同一个 OTLP 端点（配置了才外发，否则只进本地缓冲），
        // 采集到的日志自动带上当前 Span 的 traceId，从而能和链路关联。
        installLogBridge();
    }

    /**
     * 装配日志收敛入口。
     *
     * <p>端点为空的宿主只保留进程内缓冲（链路详情仍可看到日志），不产生任何外发流量。</p>
     */
    private void installLogBridge() {
        try {
            // 优先用完整 setting（认证/连接器/压缩都在里面）；只有裸 endpoint 时才退回 of(endpoint)。
            // 旧实现只看 this.endpoint：spanProcessor 场景下 endpoint 为空 → 日志桥拿到 null、
            // 只进本地缓冲永不外发，而 Span 却在正常外发——两边分叉。
            com.chua.opentelemetry.support.otlp.OtlpSetting setting = this.otlpSetting;
            if (setting == null || !setting.usable()) {
                setting = this.endpoint == null || this.endpoint.isBlank()
                        ? null
                        : com.chua.opentelemetry.support.otlp.OtlpSetting.of(this.endpoint);
            }
            com.chua.opentelemetry.support.otlp.OtlpLogBridge.install(setting, this.serviceName, hostName());
        } catch (Throwable e) {
            // 观测设施装配失败不能影响业务启动
            log.warn("[OpenTelemetry] 日志收敛装配失败: {}", e.toString());
        }
    }

    /**
     * 本机主机名（实例名）。
     *
     * @return 主机名，取不到返回 localhost
     */
    private static String hostName() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (Throwable e) {
            return "localhost";
        }
    }
}
