package com.chua.common.support.ai.chat;

import com.chua.common.support.ai.chat.route.RouteTarget;
import com.chua.common.support.network.ip.pool.IpPool;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * AI 对话客户端配置
 *
 * <p>封装与 AI 大模型通信所需的全部配置参数，包括认证信息、模型参数、
 * 网络代理等。通过 Builder 模式构建，支持部分字段可选。
 *
 * @author CH
 * @since 2026/07/15
 */
@Data
@Builder(toBuilder = true)
public class ChatClientSetting {

    /**
     * AI 服务商名称
     *
     * <p>用于 SPI 查找对应的 {@link ChatClient} 实现，
     * 如 "openai"、"deepseek"、"zhipu" 等。
     */
    private String provider;

    /**
     * API 请求基础地址
     *
     * <p>服务端 API 的完整基础 URL，例如 "https://api.openai.com/v1"。
     * 若为空则使用实现类提供的默认地址。
     */
    private String baseUrl;

    /**
     * API 密钥
     *
     * <p>用于身份认证的 API Key。
     */
    private String appKey;

    /**
     * API 密钥（备用）
     *
     * <p>部分服务商需要额外密钥或签名密钥。
     */
    private String appSecret;

    /**
     * 默认模型名称
     *
     * <p>未通过链式调用指定模型时使用的默认值，
     * 如 "gpt-3.5-turbo"、"deepseek-chat"。
     */
    private String model;

    /**
     * 默认温度参数
     *
     * <p>控制生成文本的随机性，取值范围 [0.0, 2.0]。
     * 未通过链式调用指定时使用此值。
     */
    private Double temperature;

    /**
     * 默认最大输出 Token 数
     *
     * <p>限制每次请求生成的最大 Token 数量。
     * 未通过链式调用指定时使用此值。
     */
    private Integer maxTokens;

    /**
     * 默认 Top-P 采样参数
     *
     * <p>核采样参数，控制生成文本的多样性。
     * 值越小生成内容越确定。
     */
    private Double topP;

    /**
     * 默认系统提示词
     *
     * <p>未通过链式调用指定时使用的系统提示词。
     */
    private String system;

    /**
     * 默认工具（函数调用）定义列表
     *
     * <p>未通过链式调用指定时使用的工具列表。
     */
    private List<ChatTool> tools;

    /**
     * 默认工具选择策略（tool_choice）
     *
     * <p>取值约定：auto / none / required / 指定工具名称。
     */
    private String toolChoice;

    /**
     * 默认停止序列
     */
    private List<String> stop;

    /**
     * 默认随机种子
     */
    private Long seed;

    /**
     * 默认响应格式
     *
     * <p>取值约定：text / json_object / json_schema。
     */
    private String responseFormat;

    /**
     * HTTP 代理地址
     *
     * <p>格式示例：
     * <ul>
     *   <li>HTTP 代理：http://127.0.0.1:7890</li>
     *   <li>SOCKS5 代理：socks5://127.0.0.1:1080</li>
     * </ul>
     */
    private String proxy;

    /**
     * IP 池（null = 不启用轮换）。
     *
     * <p>设置后每次调用从池借出一个出口 IP 作为代理，优先于 {@link #proxy} 静态配置；
     * 池空时回落 {@link #proxy}，再无则直连。条目协议支持 http 与 socks5
     * （经 {@link com.chua.common.support.network.ip.pool.IpEntry#proxyString()} 表达）。</p>
     */
    private IpPool ipPool;

    /**
     * 请求超时时间（毫秒）
     *
     * <p>控制单次 HTTP 请求的整体超时（含连接、读取以及流式首包/空闲等待）。
     * null 或 &lt;=0 表示使用提供商实现的默认超时。
     */
    private Long timeoutMillis;

    /**
     * 自定义 HTTP 请求头
     *
     * <p>每次请求都会携带这些额外的 HTTP 头，用于服务商要求的自定义认证头、
     * 路由头等场景。优先级高于 SDK 默认头。</p>
     */
    private Map<String, String> extraHeaders;

    /**
     * 认证方案
     *
     * <p>取值：{@code api_key} / {@code bearer} / {@code oauth} / {@code none}。
     * {@code none} 表示不发送任何认证头（本地模型或内网免鉴权服务）。
     * 为空时按 {@code api_key} 处理。</p>
     *
     * @see AuthHeaders
     */
    private String authScheme;

    /**
     * 认证头名称覆盖
     *
     * <p>为空时使用标准 {@code Authorization}。部分服务商只认特定头，
     * 例如 Dots Studio 只接受 {@code api-key}。</p>
     */
    private String authHeader;

    /**
     * 认证值前缀覆盖
     *
     * <p>为空时使用标准 {@code "Bearer "}。需要「无前缀」时显式传空串。</p>
     */
    private String authPrefix;

    /**
     * 模型指标 / 价格数据端点 URL
     *
     * <p>部分服务商（如 Pollinations、OpenRouter 等）除了 {@code GET /models}
     * 模型目录外，还提供携带价格、{@code supported_endpoints}、
     * {@code supported_parameters} 等维度的「模型指标」端点，例如
     * {@code https://gen.pollinations.ai/models?reliability=all}。
     * 服务商可在 provider 的 {@code extra.metrics_url} 中配置该 URL；
     * 非空时 {@link ChatClient#indicator()} 默认返回基于此 URL 的
     * {@link ChatClientIndicator} 实现，为空时返回 {@code null}（不支持）。</p>
     *
     * <p>该 URL 的请求头（认证等）跟随 {@link #extraHeaders} 与认证方案配置。</p>
     */
    private String metricsUrl;

    /**
     * 路由表：模型（或上游前缀）→ 路由目标
     *
     * <p>仅供路由型客户端
     * （{@link com.chua.common.support.ai.chat.route.RouterChatClient}）使用，普通客户端忽略。
     * 键可以是完整模型名（如 {@code glm-4.7}），也可以是上游前缀（如 {@code kilo}，
     * 用于 {@code kilo/glm-4.7} 这类带前缀的模型）；{@code default} 为兜底路由。</p>
     *
     * <p>数据通常来自供应商 {@code extra.routes}，由上层按数据库配置装配后下发。</p>
     */
    private Map<String, RouteTarget> routes;

    /**
     * 透传响应头名单：上游返回的这些响应头会被捕获，交给上层写回自己的 HTTP 响应。
     *
     * <p>只对同步调用生效（SSE 流式开流后无法再补响应头）。为空表示不捕获。</p>
     */
    private List<String> passthroughResponseHeaders;

    /**
     * 是否使用 GPU（本地推理引擎专用：llama.cpp / onnxruntime / pytorch 等）
     *
     * <p>null 表示跟随 {@code deeplearning.device} 系统属性（默认 auto）。</p>
     */
    private Boolean useGpu;

    /**
     * 分配给 GPU 的层数（llama.cpp 专用；-1 = 全部层，0 = 纯 CPU）
     *
     * <p>仅当 {@link #useGpu} 为 true 时生效。</p>
     */
    private Integer gpuLayers;

    /**
     * 上下文窗口大小（llama.cpp / 多数本地推理引擎）
     */
    private Integer ctxSize;

    /**
     * Top-K 采样参数（llama.cpp 专用）
     */
    private Integer topK;

    /**
     * 推理线程数（llama.cpp 专用；null = 自动按 CPU 核心数）
     */
    private Integer threads;

    /**
     * 设备设置（auto / cpu / gpu / cuda），仅本地推理引擎使用
     *
     * <p>优先级：显式设置 &gt; 系统属性 {@code deeplearning.device}。null 表示跟随系统属性。</p>
     */
    private String deviceSetting;

    /**
     * 协议转换连接器（{@code TransferConnector} SPI 名）
     *
     * <p>非空时 {@link ChatClient#create(ChatClientSetting)} 会在创建客户端后按该连接器声明的
     * 输入/输出协议自动做一次协议桥接：请求按「输入协议」构造、经连接器转换为「输出协议」后
     * 转发到 {@link #baseUrl}，响应再还原回「输入协议」。适用于调用方协议与上游协议不一致的
     * 网关场景，例如 {@code response-to-chat}（Responses → Chat Completions）、
     * {@code chat-to-response}（Chat Completions → Responses）与
     * {@code claude-code-to-response}（Claude Code Messages → Responses）。</p>
     *
     * <p>连接器未注册、协议方向不受支持或缺少 baseUrl 时保持原客户端并告警，不会让创建失败。</p>
     */
    private String transferConnector;
}
