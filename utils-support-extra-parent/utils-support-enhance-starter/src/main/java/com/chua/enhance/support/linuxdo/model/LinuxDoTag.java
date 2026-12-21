package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Linux.do 标签（/tags.json 或主题上的标签引用）。
 *
 * <p>Linux.do 的标签对象形如 {@code {"id":31,"name":"标签","slug":"31-tag"}}；
 * {@code /tags.json} 的计数使用 {@code count} 字段，标准 Discourse 使用
 * {@code topic_count}，两者均兼容。</p>
 *
 * @param id          标签 ID
 * @param name        名称
 * @param slug        URL slug
 * @param topicCount  主题数
 * @param description 描述
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoTag(
        long id,
        String name,
        String slug,
        @JsonProperty("topic_count") @JsonAlias("count") int topicCount,
        String description) {

    /**
     * 标签展示名：name 为空时回落 slug。
     *
     * @return 展示名
     */
    public String displayName() {
        if (name != null && !name.isBlank()) {
            return name;
        }
        return slug == null ? "" : slug;
    }
}
