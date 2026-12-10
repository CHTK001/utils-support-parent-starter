package com.chua.cloudflare.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Cloudflare 分页结果。
 *
 * <p>Cloudflare 的列表端点统一返回 {@code result}（数组）与 {@code result_info}
 * （分页元数据）。本 record 把二者打包，供调用方按页遍历，无需再手工解析。</p>
 *
 * <p>分页元数据支持两种形态，由各端点决定：
 * <ul>
 *   <li><b>页码分页</b>：{@code result_info} 含 {@code page} / {@code per_page} / {@code total_pages}，
 *       调用方用 {@link #page()} / {@link #totalPages()} 推进；</li>
 *   <li><b>游标分页</b>：{@code result_info} 含 {@code cursor}（如 KV keys、R2 buckets），
 *       调用方用 {@link #cursor()} 作为下一次请求的游标参数，直到为空。</li>
 * </ul>
 * 两种形态可同时存在（部分端点既给 page 也给 cursor），均原样透出。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @param items   当前页结果数组（不可变）
 * @param resultInfo 原始 {@code result_info}（不可变）
 */
public record CloudflarePage(List<Map<String, Object>> items, Map<String, Object> resultInfo) {

    /**
     * 规范构造器：对结果数组与分页元数据做防御性拷贝并拒绝空值。
     *
     * <p>value class 前置条件——集合组件必须深不可变。此处保留元素可空性
     * （JSON 响应可能含 null 值），因此使用 unmodifiable 包装而非 {@code copyOf}。</p>
     *
     * @param items       当前页结果数组
     * @param resultInfo  分页元数据
     */
    public CloudflarePage {
        items = Collections.unmodifiableList(
                Wraps.list(Objects.requireNonNull(items, "items 不能为 null")));
        resultInfo = Collections.unmodifiableMap(
                Wraps.linkedMap(Objects.requireNonNull(resultInfo, "resultInfo 不能为 null")));
    }

    /**
     * 从响应体构造分页结果（{@code result} 与 {@code result_info}）。
     *
     * @param raw 响应体解析后的映射
     * @return 分页结果；{@code raw} 为空时返回空页
     */
    @SuppressWarnings("unchecked")
    public static CloudflarePage from(Object raw) {
        return from(raw, null);
    }

    /**
     * 从响应体构造分页结果，支持 {@code result} 为对象、结果数组嵌在字段里的端点。
     *
     * <p>多数列表端点的 {@code result} 直接是数组；R2 桶列表等端点的 {@code result}
     * 是对象（如 {@code {"buckets": [...]}}），此时传入 {@code resultField}（如 {@code "buckets"}）
     * 取出真正的数组。</p>
     *
     * @param raw         响应体解析后的映射
     * @param resultField 结果数组所在字段名；为 null 时 {@code result} 本身即数组
     * @return 分页结果；{@code raw} 为空时返回空页
     */
    @SuppressWarnings("unchecked")
    public static CloudflarePage from(Object raw, String resultField) {
        if (!(raw instanceof Map<?, ?> map)) {
            return new CloudflarePage(List.of(), Map.of());
        }
        Object result = map.get("result");
        if (StringUtils.isNotEmpty(resultField) && result instanceof Map<?, ?> resultMap) {
            result = resultMap.get(resultField);
        }
        var items = Wraps.<Map<String, Object>>list();
        if (result instanceof List<?> list) {
            for (var item : list) {
                if (item instanceof Map<?, ?> itemMap) {
                    items.add((Map<String, Object>) itemMap);
                }
            }
        }
        Object info = map.get("result_info");
        var resultInfo = info instanceof Map<?, ?> infoMap
                ? (Map<String, Object>) infoMap
                : Wraps.<String, Object>linkedMap();
        return new CloudflarePage(items, resultInfo);
    }

    /**
     * 当前页条数。
     *
     * @return 条数
     */
    public int size() {
        return items.size();
    }

    /**
     * 是否还有下一页（页码分页：当前页非满页或未到末页；游标分页：游标非空）。
     *
     * @return true 表示可继续翻页
     */
    public boolean hasNext() {
        var cursor = cursor();
        if (StringUtils.isNotEmpty(cursor)) {
            return true;
        }
        var totalPages = totalPages();
        var page = page();
        if (totalPages != null && page != null) {
            return page < totalPages;
        }
        var count = count();
        var perPage = perPage();
        if (count != null && perPage != null && perPage > 0) {
            return size() >= perPage && page == null;
        }
        return size() > 0 && (count == null || count > size());
    }

    /**
     * 当前页码（{@code result_info.page}）。
     *
     * @return 页码，缺失时返回 null
     */
    public Long page() {
        return asLong(resultInfo.get("page"));
    }

    /**
     * 每页条数（{@code result_info.per_page}）。
     *
     * @return 每页条数，缺失时返回 null
     */
    public Long perPage() {
        return asLong(resultInfo.get("per_page"));
    }

    /**
     * 本页条数（{@code result_info.count}）。
     *
     * @return 本页条数，缺失时返回 null
     */
    public Long count() {
        return asLong(resultInfo.get("count"));
    }

    /**
     * 总条数（{@code result_info.total_count}）。
     *
     * @return 总条数，缺失时返回 null
     */
    public Long totalCount() {
        return asLong(resultInfo.get("total_count"));
    }

    /**
     * 总页数（{@code result_info.total_pages}）。
     *
     * @return 总页数，缺失时返回 null
     */
    public Long totalPages() {
        return asLong(resultInfo.get("total_pages"));
    }

    /**
     * 游标（{@code result_info.cursor}），用于游标分页端点。
     *
     * @return 游标，缺失或为空时返回 null
     */
    public String cursor() {
        Object cursor = resultInfo.get("cursor");
        return cursor == null ? null : cursor.toString();
    }

    /**
     * 把数值节点安全转换为 Long。
     *
     * @param value 原始值
     * @return Long，非数值时返回 null
     */
    private static Long asLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s && StringUtils.isNotEmpty(s)) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
