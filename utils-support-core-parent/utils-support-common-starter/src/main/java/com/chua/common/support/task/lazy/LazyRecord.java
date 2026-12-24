package com.chua.common.support.task.lazy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lazy 聚合任务的标准输出记录。
 *
 * <p>一条记录表示一次「唯一事件」：{@code id} 标识业务对象（如车牌号、卡号或闸机/门禁标识），
 * {@code event} 为标准化事件名，{@code idempotencyKey} 为幂等键（缺省为空串，由插件用
 * 包体摘要兜底）。同一窗口内以 {@link #dedupeKey()}（id + event + 幂等键）去重，
 * 输出按 {@code timestamp} 升序、同时间按到达顺序排列。</p>
 *
 * @param id             业务对象标识（不可为空）
 * @param event          事件名（不可为空）
 * @param idempotencyKey 幂等键（可为 null，构造时归一为空串）
 * @param timestamp      事件时间（毫秒时间戳，用于排序）
 * @param source         来源（设备/闸机/门禁标识，可为 null）
 * @param attributes     标准字段快照（不可变副本）
 * @author CH
 * @since 4.0.0.52
 */
public record LazyRecord(
        String id,
        String event,
        String idempotencyKey,
        long timestamp,
        String source,
        Map<String, Object> attributes) {

    /**
     * 紧凑构造器：校验必填字段并冻结属性。
     *
     * @param id             业务对象标识
     * @param event          事件名
     * @param idempotencyKey 幂等键
     * @param timestamp      事件时间（毫秒）
     * @param source         来源
     * @param attributes     标准字段
     */
    public LazyRecord {
        if (id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("LazyRecord.id 不能为空");
        }
        if (event == null || event.trim().isEmpty()) {
            throw new IllegalArgumentException("LazyRecord.event 不能为空");
        }
        id = id.trim();
        event = event.trim();
        idempotencyKey = idempotencyKey == null ? "" : idempotencyKey.trim();
        attributes = attributes == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }

    /**
     * 窗口去重键：id + event + 幂等键（以 NUL 分隔，避免字段拼接歧义）。
     *
     * @return 去重键
     */
    public String dedupeKey() {
        return id + '\u0000' + event + '\u0000' + idempotencyKey;
    }

    /**
     * 读取标准字段原始值。
     *
     * @param key 字段名
     * @return 字段值；不存在返回 null
     */
    public Object attribute(String key) {
        return key == null ? null : attributes.get(key);
    }

    /**
     * 读取标准字段文本值。
     *
     * @param key 字段名
     * @return 文本；不存在返回 null
     */
    public String attributeString(String key) {
        Object value = attribute(key);
        return value == null ? null : String.valueOf(value);
    }
}
