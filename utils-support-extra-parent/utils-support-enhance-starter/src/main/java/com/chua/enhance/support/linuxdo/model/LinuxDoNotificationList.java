package com.chua.enhance.support.linuxdo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Linux.do 通知列表响应（/notifications.json）。
 *
 * @param notifications 通知列表
 * @author CH
 * @since 4.0.0.51
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LinuxDoNotificationList(List<LinuxDoNotification> notifications) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public LinuxDoNotificationList {
        notifications = notifications == null ? List.of() : List.copyOf(notifications);
    }
}
