package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Linux.do 主题摘要（Discourse topic list 条目）。
 *
 * @param id                 主题 ID
 * @param title              标题
 * @param fancyTitle         富文本标题（可能含 HTML 实体）
 * @param slug               URL slug
 * @param postsCount         帖子总数
 * @param replyCount         回复数
 * @param highestPostNumber  最高楼层号
 * @param imageUrl           主题缩略图
 * @param excerpt            摘要
 * @param createdAt          创建时间（ISO-8601）
 * @param lastPostedAt       最后回复时间（ISO-8601）
 * @param bumpedAt           最后顶起时间（ISO-8601）
 * @param categoryId         分类 ID
 * @param tags               标签
 * @param views              浏览数
 * @param likeCount          点赞数
 * @param pinned             是否置顶
 * @param closed             是否关闭
 * @param archived           是否归档
 * @param unseen             是否有未读
 * @param bookmarked         是否收藏
 * @param liked              是否已点赞
 * @param hasSummary         是否有摘要
 * @param lastPosterUsername 最后回复人
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoTopic(
        long id,
        String title,
        @JsonProperty("fancy_title") String fancyTitle,
        String slug,
        @JsonProperty("posts_count") int postsCount,
        @JsonProperty("reply_count") int replyCount,
        @JsonProperty("highest_post_number") int highestPostNumber,
        @JsonProperty("image_url") String imageUrl,
        String excerpt,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("last_posted_at") String lastPostedAt,
        @JsonProperty("bumped_at") String bumpedAt,
        @JsonProperty("category_id") Long categoryId,
        @JsonDeserialize(using = LinuxDoTagListDeserializer.class) List<LinuxDoTag> tags,
        int views,
        @JsonProperty("like_count") int likeCount,
        Boolean pinned,
        Boolean closed,
        Boolean archived,
        Boolean unseen,
        Boolean bookmarked,
        Boolean liked,
        @JsonProperty("has_summary") Boolean hasSummary,
        @JsonProperty("last_poster_username") String lastPosterUsername) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoTopic {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /**
     * 主题时间线中最近一次活动的时间文本（优先 bumped_at，其次 last_posted_at，再其次 created_at）。
     *
     * @return ISO-8601 时间文本；都缺失返回 null
     */
    public String latestActivityAt() {
        if (bumpedAt != null && !bumpedAt.isBlank()) {
            return bumpedAt;
        }
        if (lastPostedAt != null && !lastPostedAt.isBlank()) {
            return lastPostedAt;
        }
        return createdAt;
    }

    /**
     * 标签名称列表（兼容对象标签与字符串标签的统一视图）。
     *
     * @return 标签名称列表
     */
    public List<String> tagNames() {
        return tags.stream().map(LinuxDoTag::displayName).toList();
    }
}
