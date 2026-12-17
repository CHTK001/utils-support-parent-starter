package com.chua.common.support.trace.query;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceFlow;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 链路查询门面：记录与查看链路的唯一入口（业务不直接 new 实现）。
 *
 * <ul>
 *   <li>埋点：{@link #span(String, Supplier)} / {@link #span(String, Runnable)} 自动取门户上下文、
 *       记录起止与异常，结束后还原上一层上下文；</li>
 *   <li>链路追踪：{@link #spans(String)} 按 traceId 看整条链路（按开始时刻升序）；</li>
 *   <li>普通查看：{@link #recent(int)} 看最近记录、{@link #traceIds(int)} 看最近链路列表。</li>
 * </ul>
 *
 * <p>底层实现经 SPI 按优先级取用（默认 {@code memory}）；写失败只吞掉异常，绝不影响业务。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class TraceQueries {

    /**
     * 兜底实例（SPI 未装配时仍可查询，但记录只在本进程）
     */
    private static final TraceQuery FALLBACK = new MemoryTraceQuery();

    /**
     * 已解析的实现（解析一次后复用，避免每次调用新建实例导致记录丢失）
     */
    private static volatile TraceQuery resolved;

    private TraceQueries() {
    }

    /**
     * 当前查询实现。
     *
     * @return SPI 优先级最高的实现；未装配时返回进程内默认实现
     */
    public static TraceQuery query() {
        TraceQuery current = resolved;
        if (current != null) {
            return current;
        }
        synchronized (TraceQueries.class) {
            if (resolved != null) {
                return resolved;
            }
            TraceQuery candidate = null;
            try {
                ServiceProvider<TraceQuery> provider = ServiceProvider.of(TraceQuery.class);
                candidate = provider == null ? null : provider.getPriority();
            } catch (Throwable ignored) {
                // 查询实现是可选能力，解析失败退化为进程内默认
                candidate = null;
            }
            resolved = candidate == null ? FALLBACK : candidate;
            return resolved;
        }
    }

    /**
     * 重置已解析实现（测试或动态装配后用）。
     */
    public static void reset() {
        synchronized (TraceQueries.class) {
            resolved = null;
        }
    }

    /**
     * 记录一条链路节点（失败静默，不影响业务）。
     *
     * @param span 记录
     */
    public static void record(TraceSpan span) {
        try {
            query().record(span);
        } catch (Throwable ignored) {
            // 查询存储不可用不得影响业务
        }
    }

    /**
     * 埋点执行：自动开/接续链路、记录起止与异常，结束后还原上一层上下文。
     *
     * @param name 业务名称
     * @param body 执行体
     * @param <T>  返回值类型
     * @return 执行体返回值
     */
    public static <T> T span(String name, Supplier<T> body) {
        return span(name, null, body);
    }

    /**
     * 埋点执行并标注下游目标（用于服务链路图谱）。
     *
     * @param name 业务名称
     * @param peer 下游目标（服务/库/队列/外部 API），可为 {@code null}
     * @param body 执行体
     * @param <T>  返回值类型
     * @return 执行体返回值
     */
    public static <T> T span(String name, String peer, Supplier<T> body) {
        TraceContext parent = TraceFlow.current();
        TraceContext context = parent == null ? TraceFlow.start() : TraceFlow.child(parent);
        Map<String, String> attributes = decorate(peer, name);
        long start = System.currentTimeMillis();
        TraceFlow.attach(context);
        try {
            T value = body.get();
            record(finish(context, name, start, false, attributes));
            return value;
        } catch (RuntimeException e) {
            record(finish(context, name, start, true, attributes));
            throw e;
        } finally {
            if (parent == null) {
                TraceFlow.detach();
            } else {
                TraceFlow.attach(parent);
            }
        }
    }

    /**
     * 埋点执行（无返回值）。
     *
     * @param name 业务名称
     * @param body 执行体
     */
    public static void span(String name, Runnable body) {
        span(name, null, body);
    }

    /**
     * 埋点执行（无返回值）并标注下游目标。
     *
     * @param name 业务名称
     * @param peer 下游目标，可为 {@code null}
     * @param body 执行体
     */
    public static void span(String name, String peer, Runnable body) {
        span(name, peer, () -> {
            body.run();
            return null;
        });
    }

    /**
     * 按 traceId 看链路。
     *
     * @param traceId 链路标识
     * @return 节点列表（按开始时刻升序）
     */
    public static List<TraceSpan> spans(String traceId) {
        try {
            return query().spans(traceId);
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /**
     * 最近记录（跨链路，按开始时刻降序）。
     *
     * @param limit 上限
     * @return 记录列表
     */
    public static List<TraceSpan> recent(int limit) {
        try {
            return query().recent(limit);
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /**
     * 最近出现过的 traceId（去重，时间降序）。
     *
     * @param limit 上限
     * @return 链路标识列表
     */
    public static List<String> traceIds(int limit) {
        try {
            return query().traceIds(limit);
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /**
     * 清空记录。
     */
    public static void clear() {
        try {
            query().clear();
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    /**
     * 服务链路图谱（本地视角）：来源属性 {@code service}（缺省 {@code local}）→ 目标属性 {@code peer}。
     *
     * @param limit 参与聚合的最大记录数
     * @return 关系边列表（按调用次数降序）
     */
    public static List<TraceEdge> topology(int limit) {
        try {
            return query().topology(limit);
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /**
     * 检索链路记录。
     *
     * @param filter 条件，{@code null} 等价于最近 200 条
     * @return 命中的记录（最近优先）
     */
    public static List<TraceSpan> search(TraceQueryFilter filter) {
        try {
            return query().search(filter);
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /**
     * 组织一条记录的属性：下游目标 + 进程/线程 + 埋点类名与方法名。
     *
     * @param peer 下游目标，可为 {@code null}
     * @param name 业务名称（取不到调用帧时作为方法名兜底）
     * @return 属性表
     */
    private static Map<String, String> decorate(String peer, String name) {
        Map<String, String> attributes = new java.util.LinkedHashMap<>(8);
        if (peer != null && !peer.isBlank()) {
            attributes.put("peer", peer);
        }
        attributes.put("pid", Long.toString(ProcessHandle.current().pid()));
        attributes.put("thread", Thread.currentThread().getName());
        try {
            String entry = TraceQueries.class.getName();
            var frame = StackWalker.getInstance().walk(frames -> frames
                    .filter(candidate -> !candidate.getClassName().equals(entry)
                            && !candidate.getClassName().startsWith(entry + "$"))
                    .findFirst());
            frame.ifPresent(found -> {
                attributes.put("class", found.getClassName());
                attributes.put("method", found.getMethodName());
            });
        } catch (Throwable ignored) {
            // 取不到调用帧时只保留名称
        }
        if (!attributes.containsKey("method")) {
            attributes.put("method", name);
        }
        return attributes;
    }

    /**
     * 生成一条结束记录。
     *
     * @param context    上下文
     * @param name       业务名称
     * @param start      开始时刻
     * @param error      是否异常结束
     * @param attributes 扩展属性
     * @return 结束记录
     */
    private static TraceSpan finish(TraceContext context, String name, long start, boolean error,
                                    Map<String, String> attributes) {
        return new TraceSpan(context.traceId(), context.spanId(), context.parentSpanId(), name,
                context.source(), start, System.currentTimeMillis(), error, attributes);
    }
}
