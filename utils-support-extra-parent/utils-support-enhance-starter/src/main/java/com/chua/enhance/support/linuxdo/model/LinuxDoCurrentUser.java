package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Linux.do 当前登录用户响应（/session/current.json）。
 *
 * @param currentUser 当前登录用户
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoCurrentUser(
        @JsonProperty("current_user") LinuxDoUser currentUser) {
}
