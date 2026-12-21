package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Linux.do 单用户响应包装（/u/{username}.json）。
 *
 * @param user 用户信息
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoSingleUser(LinuxDoUser user) {
}
