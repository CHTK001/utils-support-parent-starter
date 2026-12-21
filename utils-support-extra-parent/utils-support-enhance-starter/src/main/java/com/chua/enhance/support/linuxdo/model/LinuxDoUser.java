package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Linux.do 用户信息（Discourse user JSON）。
 *
 * @param id            用户 ID
 * @param username      用户名
 * @param name          显示名
 * @param avatarTemplate 头像模板（含 {size} 占位符）
 * @param title         头衔
 * @param trustLevel    信任等级
 * @param moderator     是否版主
 * @param admin         是否管理员
 * @param lastSeenAt    最后在线时间
 * @param createdAt     注册时间
 * @param bioExcerpt    个人简介摘要
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoUser(
        long id,
        String username,
        String name,
        @JsonProperty("avatar_template") String avatarTemplate,
        String title,
        @JsonProperty("trust_level") Integer trustLevel,
        boolean moderator,
        boolean admin,
        @JsonProperty("last_seen_at") String lastSeenAt,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("bio_excerpt") String bioExcerpt) {

    /**
     * 未提供显示名时回落用户名。
     *
     * @return 展示名称
     */
    public String displayName() {
        return name == null || name.isBlank() ? username : name;
    }

    /**
     * 按指定尺寸展开头像模板路径。
     *
     * @param size 尺寸（如 64、120）
     * @return 头像相对路径；无模板返回 null
     */
    public String avatarPath(int size) {
        if (avatarTemplate == null || avatarTemplate.isBlank()) {
            return null;
        }
        return avatarTemplate.replace("{size}", String.valueOf(size));
    }
}
