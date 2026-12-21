package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Linux.do 分类信息。
 *
 * @param id               分类 ID
 * @param name             名称
 * @param color            颜色
 * @param textColor        文字颜色
 * @param slug             URL slug
 * @param topicCount       主题数
 * @param postCount        帖子数
 * @param description      描述（HTML）
 * @param descriptionText  描述（纯文本）
 * @param parentCategoryId 父分类 ID
 * @param readRestricted   是否限制阅读
 * @param subcategoryList  子分类
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoCategory(
        long id,
        String name,
        String color,
        @JsonProperty("text_color") String textColor,
        String slug,
        @JsonProperty("topic_count") int topicCount,
        @JsonProperty("post_count") int postCount,
        String description,
        @JsonProperty("description_text") String descriptionText,
        @JsonProperty("parent_category_id") Long parentCategoryId,
        @JsonProperty("read_restricted") Boolean readRestricted,
        @JsonProperty("subcategory_list") List<LinuxDoCategory> subcategoryList) {

    /**
     * 紧凑构造器：子分类防御性拷贝。
     */
    public LinuxDoCategory {
        subcategoryList = subcategoryList == null ? List.of() : List.copyOf(subcategoryList);
    }
}
