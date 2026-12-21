package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Linux.do 通知（/notifications.json；需要登录态）。
 *
 * @param id               通知 ID
 * @param userId           接收用户 ID
 * @param notificationType 通知类型（Discourse 枚举整数）
 * @param read             是否已读
 * @param createdAt        创建时间
 * @param postNumber       关联楼层号
 * @param topicId          关联主题 ID
 * @param slug             关联主题 slug
 * @param data             附加数据（如 topic_title、username）
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoNotification(
        long id,
        @JsonProperty("user_id") Long userId,
        @JsonProperty("notification_type") Integer notificationType,
        boolean read,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("post_number") Integer postNumber,
        @JsonProperty("topic_id") Long topicId,
        String slug,
        Map<String, Object> data) {

    /**
     * 紧凑构造器：附加数据防御性拷贝（保留 null 值，避免 Map.copyOf 遇 null 抛错）。
     */
    public LinuxDoNotification {
        data = data == null || data.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }
}
