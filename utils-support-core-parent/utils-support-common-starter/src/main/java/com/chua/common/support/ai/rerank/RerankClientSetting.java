package com.chua.common.support.ai.rerank;

import lombok.Builder;
import lombok.Data;

/**
 * 重排客户端配置。
 *
 * <p>本地实现只需要 {@code model}（配合模型注册表或系统属性目录）；远程实现
 * 使用 {@code baseUrl} + {@code appKey}。{@code maxLength} 用于截断「查询 + 文档」
 * 的 token 长度，默认 512。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Data
@Builder
public class RerankClientSetting {

    /**
     * 引擎名，用于 SPI 查找，如 "bge"、"onnx"。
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
     * 模型标识，如 "bge-reranker-v2-m3"。
     */
    private String model;

    /**
     * 最大输入长度（token），默认 512。
     */
    @Builder.Default
    private int maxLength = 512;

    /**
     * HTTP 代理地址，本地实现忽略。
     */
    private String proxy;
}
