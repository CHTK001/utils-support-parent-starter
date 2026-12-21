package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Linux.do 最新帖子流响应（/posts.json）。
 *
 * @param latestPosts 最新帖子
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoLatestPosts(
        @JsonProperty("latest_posts") List<LinuxDoPost> latestPosts) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoLatestPosts {
        latestPosts = latestPosts == null ? List.of() : List.copyOf(latestPosts);
    }
}
