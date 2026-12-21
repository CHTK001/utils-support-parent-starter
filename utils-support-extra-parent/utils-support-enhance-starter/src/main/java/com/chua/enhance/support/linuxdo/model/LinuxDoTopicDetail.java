package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Linux.do 主题详情（/t/{id}.json）。
 *
 * @param id             主题 ID
 * @param title          标题
 * @param fancyTitle     富文本标题
 * @param slug           URL slug
 * @param postsCount     帖子总数
 * @param replyCount     回复数
 * @param likeCount      点赞数
 * @param views          浏览数
 * @param createdAt      创建时间
 * @param lastPostedAt   最后回复时间
 * @param bumpedAt       最后顶起时间
 * @param categoryId     分类 ID
 * @param tags           标签
 * @param closed         是否关闭
 * @param archived       是否归档
 * @param pinned         是否置顶
 * @param visible        是否可见
 * @param postStream     帖子流（当前页帖子与完整楼层 id 流）
 * @param details        创建者/参与者等详情
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoTopicDetail(
        long id,
        String title,
        @JsonProperty("fancy_title") String fancyTitle,
        String slug,
        @JsonProperty("posts_count") int postsCount,
        @JsonProperty("reply_count") int replyCount,
        @JsonProperty("like_count") int likeCount,
        int views,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("last_posted_at") String lastPostedAt,
        @JsonProperty("bumped_at") String bumpedAt,
        @JsonProperty("category_id") Long categoryId,
        @JsonDeserialize(using = LinuxDoTagListDeserializer.class) List<LinuxDoTag> tags,
        Boolean closed,
        Boolean archived,
        Boolean pinned,
        Boolean visible,
        @JsonProperty("post_stream") PostStream postStream,
        Details details) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoTopicDetail {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /**
     * 当前响应携带的帖子列表；无数据时返回空列表。
     *
     * @return 帖子列表
     */
    public List<LinuxDoPost> posts() {
        if (postStream == null || postStream.posts() == null) {
            return List.of();
        }
        return postStream.posts();
    }

    /**
     * 完整楼层 ID 流；用于按需拉取后续页。
     *
     * @return 帖子 ID 列表
     */
    public List<Long> postIds() {
        if (postStream == null || postStream.stream() == null) {
            return List.of();
        }
        return postStream.stream();
    }

    /**
     * 主题是否包含后续页。
     *
     * @return 完整楼层流数量大于当前页帖子数时返回 true
     */
    public boolean hasMorePosts() {
        return !postIds().isEmpty() && postIds().size() > posts().size();
    }

    /**
     * 主题帖子流。
     *
     * @param posts  当前页帖子
     * @param stream 完整楼层 ID 流
     * @author CH
     * @since 4.0.0.51
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PostStream(List<LinuxDoPost> posts, List<Long> stream) {

        /**
         * 紧凑构造器：集合防御性拷贝。
         */
        public PostStream {
            posts = posts == null ? List.of() : List.copyOf(posts);
            stream = stream == null ? List.of() : List.copyOf(stream);
        }
    }

    /**
     * 主题详情。
     *
     * @param createdBy    发帖人
     * @param lastPoster   最后回复人
     * @param participants 参与者
     * @author CH
     * @since 4.0.0.51
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Details(
            @JsonProperty("created_by") LinuxDoUser createdBy,
            @JsonProperty("last_poster") LinuxDoUser lastPoster,
            List<LinuxDoUser> participants) {

        /**
         * 紧凑构造器：集合防御性拷贝。
         */
        public Details {
            participants = participants == null ? List.of() : List.copyOf(participants);
        }
    }
}
