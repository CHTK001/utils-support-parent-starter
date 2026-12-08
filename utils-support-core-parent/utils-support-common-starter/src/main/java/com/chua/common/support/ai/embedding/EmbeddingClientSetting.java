package com.chua.common.support.ai.embedding;

import lombok.Builder;
import lombok.Data;

/**
 * AI 嵌入向量客户端配置。
 * 封装与嵌入向量模型通信所需的全部配置参数，包括认证信息、模型参数等。
 * 通过 Builder 模式构建，支持部分字段可选。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Data
@Builder
public class EmbeddingClientSetting {

    /**
     * AI 服务商名称。
     * 用于 SPI 查找对应的 {@link EmbeddingClient} 实现，
     * 如 "openai"、"deepseek" 等。
     */
    private String provider;

    /**
     * API 请求基础地址。
     * 服务端 API 的完整基础 URL，例如 "https://api.openai.com/v1"。
     * 若为空则使用实现类提供的默认地址。
     */
    private String baseUrl;

    /**
     * API 密钥，用于身份认证的 API Key。
     */
    private String appKey;

    /**
     * API 密钥（备用），部分服务商需要额外密钥或签名密钥。
     */
    private String appSecret;

    /**
     * 默认模型名称。
     * 未通过链式调用指定模型时使用的默认值，
     * 如 "text-embedding-3-small"、"text-embedding-ada-002"。
     */
    private String model;

    /**
     * 输出向量维度。
     * 部分模型支持通过 dimensions 参数指定输出向量的维度数。
     * 例如 text-embedding-3-small 支持 256、512、1536 等维度。
     * 为 null 时使用模型默认维度。
     */
    private Integer dimensions;

    /**
     * HTTP 代理地址。
     * 格式示例：
     * <ul>
     *   <li>HTTP 代理：http://127.0.0.1:7890</li>
     *   <li>SOCKS5 代理：socks5://127.0.0.1:1080</li>
     * </ul>
     */
    private String proxy;

    /**
     * 输入最大序列长度（token 数），用于本地嵌入模型（如 MiniLM）。
     * 部分本地嵌入模型需要截断输入到指定最大序列长度；为 null 时由实现类决定。
     */
    private Integer maxLen;

    /**
     * 认证方案
     *
     * <p>取值：{@code api_key} / {@code bearer} / {@code oauth} / {@code none}。
     * {@code none} 表示不发送任何认证头。为空时按 {@code api_key} 处理。
     *
     * @see com.chua.common.support.ai.chat.AuthHeaders
     */
    private String authScheme;

    /**
     * 认证头名称覆盖
     *
     * <p>为空时使用标准 {@code Authorization}。
     */
    private String authHeader;

    /**
     * 认证值前缀覆盖
     *
     * <p>为空时使用标准 {@code "Bearer "}。需要「无前缀」时显式传空串。
     */
    private String authPrefix;
}
