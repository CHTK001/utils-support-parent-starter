package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Linux.do 帖子（Discourse post JSON）。
 *
 * @param id               帖子 ID
 * @param topicId          所属主题 ID
 * @param topicSlug        所属主题 slug
 * @param topicTitle       所属主题标题（/posts.json 列表会带）
 * @param postNumber       楼层号
 * @param username         用户名
 * @param userId           用户 ID
 * @param name             显示名
 * @param avatarTemplate   头像模板
 * @param cooked           渲染后的 HTML
 * @param raw              原始 Markdown（需要权限或 include_raw）
 * @param blurb            搜索摘要
 * @param excerpt          摘要
 * @param createdAt        创建时间
 * @param updatedAt        更新时间
 * @param replyCount       回复数
 * @param likeCount        点赞数
 * @param reads            阅读数
 * @param score            热度分
 * @param yours            是否当前用户发布
 * @param replyToPostNumber 回复的楼层号
 * @param postType         帖子类型
 * @param hidden           是否隐藏
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoPost(
        long id,
        @JsonProperty("topic_id") Long topicId,
        @JsonProperty("topic_slug") String topicSlug,
        @JsonProperty("topic_title") String topicTitle,
        @JsonProperty("post_number") Integer postNumber,
        String username,
        @JsonProperty("user_id") Long userId,
        String name,
        @JsonProperty("avatar_template") String avatarTemplate,
        String cooked,
        String raw,
        String blurb,
        String excerpt,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("updated_at") String updatedAt,
        @JsonProperty("reply_count") Integer replyCount,
        @JsonProperty("like_count") Integer likeCount,
        Integer reads,
        Double score,
        Boolean yours,
        @JsonProperty("reply_to_post_number") Integer replyToPostNumber,
        @JsonProperty("post_type") Integer postType,
        Boolean hidden) {

    /**
     * 帖子展示文本：优先 raw，其次 blurb/excerpt，最后 cooked。
     *
     * @return 展示文本；均为空时返回空串
     */
    public String displayText() {
        if (raw != null && !raw.isBlank()) {
            return raw;
        }
        if (blurb != null && !blurb.isBlank()) {
            return blurb;
        }
        if (excerpt != null && !excerpt.isBlank()) {
            return excerpt;
        }
        return cooked == null ? "" : cooked;
    }
}
