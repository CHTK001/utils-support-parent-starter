package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Linux.do 分类列表响应（/categories.json）。
 *
 * @param categoryList 分类列表主体
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoCategoryList(
        @JsonProperty("category_list") CategoryList categoryList) {

    /**
     * 提取分类列表；无数据时返回空列表。
     *
     * @return 分类列表
     */
    public List<LinuxDoCategory> categories() {
        if (categoryList == null || categoryList.categories() == null) {
            return List.of();
        }
        return categoryList.categories();
    }

    /**
     * 分类列表主体。
     *
     * @param categories 分类
     * @author CH
     * @since 4.0.0.51
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CategoryList(List<LinuxDoCategory> categories) {

        /**
         * 紧凑构造器：集合防御性拷贝。
         */
        public CategoryList {
            categories = categories == null ? List.of() : List.copyOf(categories);
        }
    }
}
