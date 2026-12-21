package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Linux.do 主题列表响应（latest / top / hot / new / category / filter 等列表接口共用）。
 *
 * @param users     列表涉及的用户
 * @param topicList 主题列表主体
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoTopicList(
        List<LinuxDoUser> users,
        @JsonProperty("topic_list") TopicList topicList) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoTopicList {
        users = users == null ? List.of() : List.copyOf(users);
    }

    /**
     * 提取主题列表；无数据时返回空列表。
     *
     * @return 主题列表
     */
    public List<LinuxDoTopic> topics() {
        if (topicList == null || topicList.topics() == null) {
            return List.of();
        }
        return topicList.topics();
    }

    /**
     * 每页条数。
     *
     * @return 每页条数；未知返回 0
     */
    public int perPage() {
        return topicList == null ? 0 : topicList.perPage();
    }

    /**
     * 是否还有下一页。
     *
     * @return 存在 more_topics_url 时返回 true
     */
    public boolean hasMore() {
        return topicList != null && topicList.moreTopicsUrl() != null && !topicList.moreTopicsUrl().isBlank();
    }

    /**
     * 主题列表主体。
     *
     * @param canCreateTopic 当前用户是否可发帖
     * @param perPage        每页条数
     * @param topics         主题列表
     * @param moreTopicsUrl  下一页地址
     * @param topTags        热门标签
     * @param filter         生效的过滤条件
     * @author CH
     * @since 4.0.0.51
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TopicList(
            @JsonProperty("can_create_topic") boolean canCreateTopic,
            @JsonProperty("per_page") int perPage,
            List<LinuxDoTopic> topics,
            @JsonProperty("more_topics_url") String moreTopicsUrl,
            @JsonProperty("top_tags") @JsonDeserialize(using = LinuxDoTagListDeserializer.class)
            List<LinuxDoTag> topTags,
            String filter) {

        /**
         * 紧凑构造器：集合防御性拷贝。
         */
        public TopicList {
            topics = topics == null ? List.of() : List.copyOf(topics);
            topTags = topTags == null ? List.of() : List.copyOf(topTags);
        }
    }
}
