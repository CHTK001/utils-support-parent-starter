package com.chua.common.support.ai.moderation;

import lombok.Builder;
import lombok.Data;

/**
 * 内容审核客户端配置。
 *
 * @author CH
 * @since 4.0.0.52
 */
@Data
@Builder
public class ModerationClientSetting {

    /**
     * 引擎名，用于 SPI 查找，如 "toxic-bert"。
     */
    private String provider;

    /**
     * API 基础地址，本地实现忽略。
     */
    private String baseUrl;

    /**
     * API 密钥，本地实现忽略。
     */
    private String appKey;

    /**
     * 模型标识，如 "toxic-bert"。
     */
    private String model;

    /**
     * 最大输入长度（token），默认 512。
     */
    @Builder.Default
    private int maxLength = 512;

    /**
     * 命中阈值，默认 0.5。
     */
    @Builder.Default
    private double threshold = 0.5d;

    /**
     * HTTP 代理地址，本地实现忽略。
     */
    private String proxy;
}
