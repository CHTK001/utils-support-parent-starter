package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Linux.do 搜索结果（/search.json；Linux.do 上通常需要登录态）。
 *
 * @param posts      命中的帖子
 * @param topics     命中的主题
 * @param users      命中的用户
 * @param categories 命中的分类
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoSearchResult(
        List<LinuxDoPost> posts,
        List<LinuxDoTopic> topics,
        List<LinuxDoUser> users,
        List<LinuxDoCategory> categories) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoSearchResult {
        posts = posts == null ? List.of() : List.copyOf(posts);
        topics = topics == null ? List.of() : List.copyOf(topics);
        users = users == null ? List.of() : List.copyOf(users);
        categories = categories == null ? List.of() : List.copyOf(categories);
    }
}
