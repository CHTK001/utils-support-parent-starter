package com.chua.common.support.network.server.io;

import java.util.List;

/**
 * I/O 后端解析结果。
 *
 * @param requested      用户请求的模式
 * @param selected       最终选择的后端名称（例如 jdk-nio、netty-nio、epoll）
 * @param actual         实际生效的后端（框架校验后的值；未校验时与 selected 相同）
 * @param family         传输家族
 * @param platform       平台标识：linux/windows/macos/bsd/other
 * @param fallbackReason 降级原因，{@link IoFallbackReason#NONE} 表示未降级
 * @param jvmFixed       true 表示传输由 JVM 固定，配置无法改变
 * @param candidates     候选链，按优先级排列，便于日志与排障
 * @author CH
 * @since 4.0.0.51
 */
public record IoBackendSelection(IoMode requested,
                                 String selected,
                                 String actual,
                                 TransportFamily family,
                                 String platform,
                                 IoFallbackReason fallbackReason,
                                 boolean jvmFixed,
                                 List<String> candidates) {

    /**
     * 紧凑构造器：候选链做防御性拷贝。
     */
    public IoBackendSelection {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    /**
     * 是否发生降级。
     *
     * @return true 表示 selected 不是请求的首选
     */
    public boolean fallback() {
        return fallbackReason != IoFallbackReason.NONE;
    }

    /**
     * 生成单行摘要，供启动日志使用。
     *
     * @return 摘要
     */
    public String summary() {
        return "requested=" + requested.value()
                + " selected=" + selected
                + " actual=" + actual
                + " platform=" + platform
                + " family=" + family
                + " fallback=" + fallbackReason
                + (jvmFixed ? " transport=fixed-by-jvm" : "")
                + " candidates=" + candidates;
    }
}
