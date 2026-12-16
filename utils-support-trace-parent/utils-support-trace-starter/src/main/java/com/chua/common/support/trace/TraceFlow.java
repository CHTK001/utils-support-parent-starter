package com.chua.common.support.trace;

import com.chua.common.support.spi.ServiceProvider;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * 链路追踪统一门户：全局唯一 {@code traceId}、线程上下文、数据来源/解析器/转化器 SPI 的唯一入口。
 *
 * <p>对外只暴露静态门面，业务不直接 new 任何实现：</p>
 * <ul>
 *   <li>读：{@link #current()} / {@link #traceId()} / {@link #spanId()}（先看本地绑定，再看可用数据来源）；</li>
 *   <li>建：{@link #start()} / {@link #start(String)} / {@link #child(TraceContext)}；</li>
 *   <li>绑：{@link #attach} / {@link #detach} / {@link #run} / {@link #supply} / {@link #wrap}；</li>
 *   <li>传：{@link #injectHeader()}（W3C {@code traceparent}）/ {@link #extract(String)} / {@link #extract(Map)}；</li>
 *   <li>发现：{@link #sources()} / {@link #source()} / {@link #fromSource(String)} / {@link #parser(String)} / {@link #converter(String)}。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class TraceFlow {

    /**
     * 自建链路来源名
     */
    public static final String LOCAL = "local";

    /**
     * W3C 头名
     */
    public static final String TRACEPARENT = "traceparent";

    private TraceFlow() {
    }

    // ==================== 读取 ====================

    /**
     * 取当前线程上下文：优先本地绑定，其次任一可用数据来源。
     *
     * @return 上下文，无链路返回 {@code null}
     */
    public static TraceContext current() {
        TraceContext local = TraceContextHolder.get();
        if (local != null) {
            return local;
        }
        TraceSource source = source();
        return source == null ? null : source.current();
    }

    /**
     * 当前 traceId。
     *
     * @return traceId，无链路返回 {@code null}
     */
    public static String traceId() {
        TraceContext context = current();
        return context == null ? null : context.traceId();
    }

    /**
     * 当前 spanId。
     *
     * @return spanId，无链路返回 {@code null}
     */
    public static String spanId() {
        TraceContext context = current();
        return context == null ? null : context.spanId();
    }

    // ==================== 创建 ====================

    /**
     * 开启一条新链路（生成全局唯一 traceId）。
     *
     * @return 根上下文（来源 {@value #LOCAL}）
     */
    public static TraceContext start() {
        TraceIdGenerator generator = generator(null);
        return new TraceContext(generator.newTraceId(), null, generator.newSpanId(), null, LOCAL, true);
    }

    /**
     * 以指定 traceId 开启链路（接入上游链路时用）。
     *
     * @param traceId 上游 traceId
     * @return 根上下文
     */
    public static TraceContext start(String traceId) {
        TraceIdGenerator generator = generator(null);
        return new TraceContext(traceId, null, generator.newSpanId(), null, LOCAL, true);
    }

    /**
     * 以指定 traceId/spanId 开启链路。
     *
     * @param traceId traceId
     * @param spanId  spanId
     * @return 上下文
     */
    public static TraceContext start(String traceId, String spanId) {
        return new TraceContext(traceId, null, spanId, null, LOCAL, true);
    }

    /**
     * 派生当前链路的下一个节点。
     *
     * @param parent 父上下文，{@code null} 时等价 {@link #start()}
     * @return 子上下文
     */
    public static TraceContext child(TraceContext parent) {
        if (parent == null) {
            return start();
        }
        return parent.child(generator(null).newSpanId());
    }

    // ==================== 绑定 ====================

    /**
     * 绑定上下文到当前线程，并同步到所有可写的数据来源（如 MDC）。
     *
     * @param context 上下文
     */
    public static void attach(TraceContext context) {
        TraceContextHolder.set(context);
        if (context == null) {
            return;
        }
        ServiceProvider<TraceSource> provider = ServiceProvider.of(TraceSource.class);
        if (provider == null) {
            return;
        }
        for (TraceSource source : provider.collect()) {
            try {
                source.inject(context);
            } catch (Throwable ignored) {
                // 单个来源写入失败不影响其它来源
            }
        }
    }

    /**
     * 解除当前线程绑定，并清空各数据来源。
     */
    public static void detach() {
        TraceContextHolder.clear();
        ServiceProvider<TraceSource> provider = ServiceProvider.of(TraceSource.class);
        if (provider == null) {
            return;
        }
        for (TraceSource source : provider.collect()) {
            try {
                source.clear();
            } catch (Throwable ignored) {
                // 清理失败忽略
            }
        }
    }

    /**
     * 在绑定上下文的作用域内执行。
     *
     * @param context 上下文
     * @param action  执行体
     */
    public static void run(TraceContext context, Runnable action) {
        TraceContextHolder.run(context, action);
    }

    /**
     * 在绑定上下文的作用域内执行并返回值。
     *
     * @param context 上下文
     * @param action  执行体
     * @param <T>     返回值类型
     * @return 执行体返回值
     */
    public static <T> T supply(TraceContext context, Supplier<T> action) {
        return TraceContextHolder.supply(context, action);
    }

    /**
     * 包装 Runnable：执行时绑定给定上下文。
     *
     * @param context 上下文
     * @param task    任务
     * @return 包装后任务
     */
    public static Runnable wrap(TraceContext context, Runnable task) {
        return TraceContextHolder.wrap(context, task);
    }

    /**
     * 包装 Callable：执行时绑定给定上下文。
     *
     * @param context 上下文
     * @param task    任务
     * @param <T>     结果类型
     * @return 包装后任务
     */
    public static <T> Callable<T> wrap(TraceContext context, Callable<T> task) {
        return TraceContextHolder.wrap(context, task);
    }

    // ==================== 跨进程传递 ====================

    /**
     * 生成 W3C {@code traceparent} 头值。
     *
     * @return 头值；无链路时返回 {@code null}
     */
    public static String injectHeader() {
        TraceContext context = current();
        if (context == null) {
            return null;
        }
        return "00-" + context.traceId() + "-" + context.spanId() + "-" + (context.sampled() ? "01" : "00");
    }

    /**
     * 把 {@code traceparent} 写入载体。
     *
     * @param carrier 载体（如 HTTP 头表）
     * @return 写入成功返回 {@code true}
     */
    public static boolean inject(Map<String, String> carrier) {
        String header = injectHeader();
        if (header == null || carrier == null) {
            return false;
        }
        carrier.put(TRACEPARENT, header);
        return true;
    }

    /**
     * 解析字符串载体：依次询问所有已注册解析器，首个命中即返回。
     *
     * @param carrier 载体
     * @return 上下文，解析不出返回 {@code null}
     */
    public static TraceContext extract(String carrier) {
        if (carrier == null || carrier.isBlank()) {
            return null;
        }
        ServiceProvider<TraceParser> provider = ServiceProvider.of(TraceParser.class);
        if (provider == null) {
            return null;
        }
        for (TraceParser parser : provider.collect()) {
            try {
                if (parser.supports(carrier)) {
                    TraceContext context = parser.parse(carrier);
                    if (context != null) {
                        return context;
                    }
                }
            } catch (Throwable ignored) {
                // 单个解析器异常继续下一个
            }
        }
        return null;
    }

    /**
     * 解析 KV 载体（如 HTTP 头）。
     *
     * @param carrier 载体
     * @return 上下文，解析不出返回 {@code null}
     */
    public static TraceContext extract(Map<String, String> carrier) {
        if (carrier == null || carrier.isEmpty()) {
            return null;
        }
        ServiceProvider<TraceParser> provider = ServiceProvider.of(TraceParser.class);
        if (provider != null) {
            for (TraceParser parser : provider.collect()) {
                try {
                    TraceContext context = parser.parse(carrier);
                    if (context != null) {
                        return context;
                    }
                } catch (Throwable ignored) {
                    // 继续
                }
            }
        }
        String header = carrier.get(TRACEPARENT);
        return header == null ? null : extract(header);
    }

    // ==================== 发现 ====================

    /**
     * 列出当前可用的数据来源名。
     *
     * @return 名称列表（按 SPI 优先级）
     */
    public static List<String> sources() {
        List<String> names = com.chua.common.support.collection.wrap.Wraps.list();
        ServiceProvider<TraceSource> provider = ServiceProvider.of(TraceSource.class);
        if (provider == null) {
            return names;
        }
        for (TraceSource source : provider.collect()) {
            try {
                if (source.available() && !names.contains(source.name())) {
                    names.add(source.name());
                }
            } catch (Throwable ignored) {
                // 判活失败跳过
            }
        }
        return names;
    }

    /**
     * 取优先级最高的可用数据来源。
     *
     * @return 来源，无可用来源返回 {@code null}
     */
    public static TraceSource source() {
        ServiceProvider<TraceSource> provider = ServiceProvider.of(TraceSource.class);
        if (provider == null) {
            return null;
        }
        TraceSource priority = provider.getPriority();
        if (priority != null) {
            try {
                if (priority.available() && priority.current() != null) {
                    return priority;
                }
            } catch (Throwable ignored) {
                // 继续找下一个
            }
        }
        for (TraceSource candidate : provider.collect()) {
            try {
                if (candidate.available() && candidate.current() != null) {
                    return candidate;
                }
            } catch (Throwable ignored) {
                // 继续
            }
        }
        return null;
    }

    /**
     * 按名取数据来源。
     *
     * @param name 来源名
     * @return 来源，未注册返回 {@code null}
     */
    public static TraceSource fromSource(String name) {
        ServiceProvider<TraceSource> provider = ServiceProvider.of(TraceSource.class);
        return provider == null ? null : provider.getExtension(name);
    }

    /**
     * 按名取解析器。
     *
     * @param name 解析器名
     * @return 解析器，未注册返回 {@code null}
     */
    public static TraceParser parser(String name) {
        ServiceProvider<TraceParser> provider = ServiceProvider.of(TraceParser.class);
        return provider == null ? null : provider.getExtension(name);
    }

    /**
     * 按名取转化器；未注册时返回恒等转化器。
     *
     * @param name 转化器名，可为 {@code null}
     * @return 转化器（不会为 {@code null}）
     */
    public static TraceConverter converter(String name) {
        if (name != null) {
            ServiceProvider<TraceConverter> provider = ServiceProvider.of(TraceConverter.class);
            TraceConverter converter = provider == null ? null : provider.getExtension(name);
            if (converter != null) {
                return converter;
            }
        }
        return new IdentityTraceConverter();
    }

    /**
     * 按名取标识生成器；未注册时返回默认生成器。
     *
     * @param name 生成器名，可为 {@code null}
     * @return 生成器（不会为 {@code null}）
     */
    public static TraceIdGenerator generator(String name) {
        if (name != null) {
            ServiceProvider<TraceIdGenerator> provider = ServiceProvider.of(TraceIdGenerator.class);
            TraceIdGenerator generator = provider == null ? null : provider.getExtension(name);
            if (generator != null) {
                return generator;
            }
        }
        return new DefaultTraceIdGenerator();
    }

    /**
     * 恒等转化器（未注册转化器时的兜底，保持标识原样）。
     */
    static final class IdentityTraceConverter implements TraceConverter {

        @Override
        public String name() {
            return "identity";
        }

        @Override
        public String traceIdToWire(String traceId) {
            return traceId;
        }

        @Override
        public String traceIdFromWire(String wire) {
            return wire;
        }
    }
}
