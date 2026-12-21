package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Linux.do 标签列表响应（/tags.json）。
 *
 * @param tags 标签列表
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoTagList(List<LinuxDoTag> tags) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoTagList {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
