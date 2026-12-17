package com.chua.common.support.trace.query;

/**
 * 链路检索条件（不可变值对象）：所有字段可选，{@code null} 表示不限。
 *
 * <p>检索语义是「与」：多个条件同时满足才命中；{@code nameLike} 为不区分大小写的包含匹配，
 * {@code minCostMillis} 只对已结束节点有效。</p>
 *
 * @param traceId      链路标识（精确）
 * @param service      来源服务（对应属性 {@code service}，缺省 {@code local}）
 * @param nameLike     名称包含（不区分大小写）
 * @param errorOnly    只取异常节点，{@code null} 表示不限
 * @param minCostMillis 最小耗时（毫秒），{@code null} 表示不限
 * @param fromTime     起始时刻下界（含），{@code null} 表示不限
 * @param toTime       起始时刻上界（含），{@code null} 表示不限
 * @param limit        返回上限，缺省 200
 * @author CH
 * @since 4.0.0.51
 */
public record TraceQueryFilter(String traceId, String service, String nameLike, Boolean errorOnly,
                               Long minCostMillis, Long fromTime, Long toTime, Integer limit) {

    /**
     * 规范 limit：{@code null} 或 &lt;1 时取 200。
     */
    public TraceQueryFilter {
        limit = limit == null || limit < 1 ? 200 : limit;
    }

    /**
     * 只按 traceId 检索。
     *
     * @param traceId 链路标识
     * @return 条件
     */
    public static TraceQueryFilter traceId(String traceId) {
        return new TraceQueryFilter(traceId, null, null, null, null, null, null, 500);
    }

    /**
     * 只取异常节点。
     *
     * @param limit 上限
     * @return 条件
     */
    public static TraceQueryFilter errors(int limit) {
        return new TraceQueryFilter(null, null, null, Boolean.TRUE, null, null, null, limit);
    }

    /**
     * 判断一条记录是否命中本条件。
     *
     * @param span 记录
     * @return 命中返回 {@code true}
     */
    public boolean matches(TraceSpan span) {
        if (span == null) {
            return false;
        }
        if (traceId != null && !traceId.isBlank() && !traceId.equals(span.traceId())) {
            return false;
        }
        if (service != null && !service.isBlank()
                && !service.equalsIgnoreCase(span.attributes().getOrDefault("service", "local"))) {
            return false;
        }
        if (nameLike != null && !nameLike.isBlank()
                && !span.name().toLowerCase(java.util.Locale.ROOT)
                .contains(nameLike.toLowerCase(java.util.Locale.ROOT))) {
            return false;
        }
        if (Boolean.TRUE.equals(errorOnly) && !span.error()) {
            return false;
        }
        if (minCostMillis != null && (span.costMillis() < 0 || span.costMillis() < minCostMillis)) {
            return false;
        }
        if (fromTime != null && span.startTime() < fromTime) {
            return false;
        }
        return toTime == null || span.startTime() <= toTime;
    }
}
