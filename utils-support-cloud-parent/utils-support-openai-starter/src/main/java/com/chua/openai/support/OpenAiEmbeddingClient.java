package com.chua.openai.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.AuthHeaders;
import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.ai.embedding.EmbeddingClientSetting;
import com.chua.common.support.ai.embedding.EmbeddingResponse;
import com.chua.common.support.spi.annotations.Spi;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.embeddings.CreateEmbeddingResponse;
import com.openai.models.embeddings.Embedding;
import com.openai.models.embeddings.EmbeddingCreateParams;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import com.chua.common.support.utils.StringUtils;

/**
 * 打开AI 嵌入向量客户端。
 *
 * <p>基于 OpenAI Java SDK 的 {@link EmbeddingClient} 实现，支持 OpenAI 兼容接口的
 * 所有服务商（如 打开AI、silicon流、sense时间 等）。
 *
 * <p>通过 SPI 机制注册以下别名：
 * <ul>
 *   <li>openai — OpenAI 官方</li>
 *   <li>siliconflow — 硅基流动</li>
 *   <li>sensetime — 商汤科技</li>
 *   <li>github — GitHub Models</li>
 *   <li>gitee — Gitee AI</li>
 * </ul>
 *
 * <p>调用示例：
 * <pre>{@code
 *   float[] vector = EmbeddingClient.create("openai", "sk-xxx")
 *       .model("text-embedding-3-small")
 *       .dimensions(256)
 *       .embedding("要向量化的文本");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"openai", "siliconflow", "sensetime", "github", "gitee"})
public class OpenAiEmbeddingClient implements EmbeddingClient {

    /**
     * 打开AI 默认 API 地址
     */
    private static final String DEFAULT_URL = "https://api.openai.com/v1";

    /**
     * 默认模型名称
     */
    private static final String DEFAULT_MODEL = "text-embedding-3-small";

    /**
     * 默认向量维度
     */
    private static final int DEFAULT_DIMENSIONS = 1536;

    /**
     * 客户端配置
     */
    private final EmbeddingClientSetting setting;

    /**
     * 当前使用的模型名称
     */
    private String model;

    /**
     * 输出向量维度
     */
    private Integer dimensions;

    /**
     * 构造 打开AI 嵌入向量客户端。
     *
     * @param setting 客户端配置
     */
    public OpenAiEmbeddingClient(EmbeddingClientSetting setting) {
        this.setting = setting;
        this.model = setting.getModel();
        this.dimensions = setting.getDimensions();
    }

    /**
     * 模型
    */
    @Override
    public EmbeddingClient model(String model) {
        this.model = model;
        return this;
    }

    /**
     * 维度
    */
    @Override
    public EmbeddingClient dimensions(int dimensions) {
        this.dimensions = dimensions;
        return this;
    }

    /**
     * 嵌入
    */
    @Override
    public float[] embedding(String text) {
        if (StringUtils.isBlank(text)) {
            return new float[dimension()];
        }
        // 委托给批量方法，取第一个结果
        float[][] vectors = embeddingBatch(new String[]{text});
        return vectors.length > 0 ? vectors[0] : new float[dimension()];
    }

    /**
     * 嵌入batch
    */
    @Override
    public float[][] embeddingBatch(String[] texts) {
        if (texts == null || texts.length == 0) {
            return new float[0][];
        }
        EmbeddingCreateParams params = buildEmbeddingParams(texts);
        OpenAIClient client = null;
        try {
            client = createClient();
            CreateEmbeddingResponse response = client.embeddings().create(params);
            return parseEmbeddings(response).toArray(new float[0][]);
        } catch (Exception e) {
            log.error("OpenAI 嵌入向量请求失败: {}", e.getMessage(), e);
            throw new RuntimeException("OpenAI 嵌入向量请求失败: " + e.getMessage(), e);
        } finally {
            if (client != null) {
                try {
                    client.close();
                } catch (Exception e) {
                    log.debug("[openai] 关闭客户端失败，已忽略: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 嵌入with响应
    */
    @Override
    public EmbeddingResponse embeddingWithResponse(String text) {
        if (StringUtils.isBlank(text)) {
            return buildEmptyResponse();
        }
        // 委托给批量方法，取第一个结果
        return embeddingBatchWithResponse(new String[]{text});
    }

    /**
     * 嵌入batchwith响应
    */
    @Override
    public EmbeddingResponse embeddingBatchWithResponse(String[] texts) {
        if (texts == null || texts.length == 0) {
            return EmbeddingResponse.builder()
                    .embeddings(List.of())
                    .build();
        }
        EmbeddingCreateParams params = buildEmbeddingParams(texts);

        long startTime = System.currentTimeMillis();
        OpenAIClient client = null;
        try {
            client = createClient();
            CreateEmbeddingResponse response = client.embeddings().create(params);
            long duration = System.currentTimeMillis() - startTime;

            List<float[]> vectors = parseEmbeddings(response);
            List<EmbeddingResponse.Embedding> embeddings = buildEmbeddingList(vectors);
            AiUsage usage = buildUsage(response, duration, startTime);

            return EmbeddingResponse.builder()
                    .embeddings(embeddings)
                    .usage(usage)
                    .build();
        } catch (Exception e) {
            log.error("OpenAI 嵌入向量请求失败: {}", e.getMessage(), e);
            throw new RuntimeException("OpenAI 嵌入向量请求失败: " + e.getMessage(), e);
        } finally {
            if (client != null) {
                try {
                    client.close();
                } catch (Exception e) {
                    log.debug("[openai] 关闭客户端失败，已忽略: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
 // 打开AI SDK 客户端在每次请求中通过 尝试-with-resources 自动创建和关闭，无需额外清理
        log.debug("OpenAiEmbeddingClient 已关闭");
    }

    // ==================== 内部方法 ====================

    /**
     * 创建 打开AI HTTP 客户端。
     *
     * @return OpenAI 客户端实例
     */
    private OpenAIClient createClient() {
        // 认证方案显式要求凭据（bearer / api_key / oauth）却没给 Key 时快速失败：
        // 否则 SDK 会带着空 Key 发出请求，只在上游得到 401。authScheme 为空或 none
        // 属免鉴权渠道（本地网关等），照常放行。
        if (StringUtils.isBlank(setting.getAppKey())
                && StringUtils.isNotBlank(setting.getAuthScheme())
                && !AuthHeaders.isNone(setting.getAuthScheme())) {
            throw new IllegalStateException("未配置 API Key：authScheme=" + setting.getAuthScheme()
                    + " 需要凭据，请在渠道配置中绑定 appKey");
        }
        OpenAIOkHttpClient.Builder clientBuilder = OpenAIOkHttpClient.builder()
                .baseUrl(normalizeBaseUrl())
                .timeout(Duration.ofSeconds(60));

        // 认证头解析：SDK 的 apiKey() 恒产生 Authorization: Bearer <key>，
        // 无法表达「api-key: <key>」这类非标准方案（如 Dots Studio 只认 api-key 头）。
        // 标准方案交给 SDK 原生通道；非标准方案改用 SDK 的 provider-authentication
        // 通道（见 OpenAiProviderAuth）——它会抑制 SDK 自动写入的认证头，
        // 目标认证头再由下面的 putHeader 承载。
        Map.Entry<String, String> auth = resolveAuthHeader();
        if (!AuthHeaders.isDefault(auth)) {
            boolean customAuth = OpenAiProviderAuth.apply(clientBuilder);
            if (!customAuth) {
                // 反射不可用（SDK 升级改名等）时的降级：退回标准 Bearer，保证请求能发出去
                clientBuilder.apiKey(setting.getAppKey());
            } else if (auth != null) {
                clientBuilder.putHeader(auth.getKey(), auth.getValue());
            }
        } else {
            clientBuilder.apiKey(setting.getAppKey());
        }

        String proxyStr = setting.getProxy();
        if (StringUtils.isNotBlank(proxyStr)) {
            clientBuilder.proxy(resolveProxy(proxyStr));
        }
        return clientBuilder.build();
    }

    /**
     * 解析认证头。
     *
     * <p>认证方案由 {@link AuthHeaders} 统一决策，{@code EmbeddingClientSetting}
     * 与 {@code ChatClientSetting} 共用同一套 {@code authScheme / authHeader / authPrefix} 语义。
     *
     * @return 认证头键值对；免鉴权或无 Key 时返回 null
     */
    private Map.Entry<String, String> resolveAuthHeader() {
        return AuthHeaders.resolve(
                setting.getAuthScheme(), setting.getAuthHeader(), setting.getAuthPrefix(), setting.getAppKey());
    }

    /**
     * 构建嵌入向量请求参数。
     *
     * @param texts 待向量化的文本数组
     * @return 请求参数
     */
    private EmbeddingCreateParams buildEmbeddingParams(String[] texts) {
        String actualModel = model != null ? model : DEFAULT_MODEL;
        EmbeddingCreateParams.Builder paramsBuilder = EmbeddingCreateParams.builder()
                .model(actualModel);

        if (texts.length == 1) {
            paramsBuilder.input(texts[0] != null ? texts[0] : "");
        } else {
            List<String> sanitized = Wraps.list(texts.length);
            for (String t : texts) {
                sanitized.add(t != null ? t : "");
            }
            paramsBuilder.inputOfArrayOfStrings(sanitized);
        }

 // 支持 维度 参数（仅 文本-嵌入-3 及以上模型支持）
        if (dimensions != null && dimensions > 0) {
            paramsBuilder.dimensions((long) dimensions);
        }

        return paramsBuilder.build();
    }

    /**
     * 将向量列表转换为 嵌入响应.嵌入 列表。
     *
     * @param vectors 浮点数向量列表
     * @return Embedding 列表
     */
    private static List<EmbeddingResponse.Embedding> buildEmbeddingList(List<float[]> vectors) {
        AtomicInteger idx = new AtomicInteger(0);
        List<EmbeddingResponse.Embedding> embeddings = Wraps.list(vectors.size());
        for (float[] v : vectors) {
            embeddings.add(EmbeddingResponse.Embedding.builder()
                    .vector(v)
                    .index(idx.getAndIncrement())
                    .dimensions(v != null ? v.length : 0)
                    .build());
        }
        return embeddings;
    }

    /**
     * 构建用量信息。
     *
     * @param response  打开AI 原始响应
     * @param duration  请求耗时（毫秒）
     * @param startTime 请求开始时间戳
     * @return 用量信息
     */
    private AiUsage buildUsage(CreateEmbeddingResponse response, long duration, long startTime) {
        String actualModel = model != null ? model : DEFAULT_MODEL;
        AiUsage.AiUsageBuilder usageBuilder = AiUsage.builder()
                .model(actualModel)
                .provider("openai")
                .startTime(startTime)
                .durationMillis(duration);

        response.usage().ifPresent(u -> usageBuilder
                .inputTokens(u.promptTokens().map(Long::intValue).orElse(null))
                .totalTokens(u.totalTokens().map(Long::intValue).orElse(null)));
        return usageBuilder.build();
    }

    /**
     * 构建空文本的默认响应。
     *
     * @return 空向量响应
     */
    private EmbeddingResponse buildEmptyResponse() {
        return EmbeddingResponse.builder()
                .embeddings(List.of(EmbeddingResponse.Embedding.builder()
                        .vector(new float[dimension()])
                        .index(0)
                        .dimensions(dimension())
                        .build()))
                .build();
    }

    /**
     * 解析 打开AI 嵌入向量响应。
     *
     * @param response 打开AI 原始响应
     * @return 浮点数向量列表
     */
    private static List<float[]> parseEmbeddings(CreateEmbeddingResponse response) {
        if (response == null || response.data().isEmpty() || response.data().get().isEmpty()) {
            return List.of();
        }

        List<float[]> results = Wraps.list(response.data().get().size());
        for (Embedding item : response.data().get()) {
            if (item == null || item.embedding().isEmpty() || item.embedding().get().isEmpty()) {
                continue;
            }
            List<Float> embedding = item.embedding().get();
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < embedding.size(); i++) {
                Float value = embedding.get(i);
                vector[i] = value == null ? 0f : value;
            }
            results.add(vector);
        }
        return results;
    }

    /**
     * 规范化 API 基础地址。
     *
     * <p>移除末尾多余的斜杠，若未配置则使用默认地址。
     *
     * @return 规范化后的 URL
     */
    private String normalizeBaseUrl() {
        String url = setting.getBaseUrl();
        if (StringUtils.isBlank(url)) {
            url = DEFAULT_URL;
        }
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /**
     * 获取当前维度（有配置值则用配置值，否则使用默认值）。
     * @return 维度的结果
     */
    private int dimension() {
        return dimensions != null ? dimensions : DEFAULT_DIMENSIONS;
    }

    /**
     * 解析代理地址字符串。
     *
     * @param proxyStr 代理地址字符串，支持 http://、socks5:// 格式
     * @return Proxy 对象，解析失败时返回 空
     */
    private static Proxy resolveProxy(String proxyStr) {
        if (StringUtils.isBlank(proxyStr)) {
            return null;
        }
        Proxy.Type proxyType;
        String hostPort;
        if (proxyStr.startsWith("socks5://") || proxyStr.startsWith("socks://")) {
            proxyType = Proxy.Type.SOCKS;
            hostPort = proxyStr.substring(proxyStr.indexOf("://") + 3);
        } else if (proxyStr.startsWith("http://")) {
            proxyType = Proxy.Type.HTTP;
            hostPort = proxyStr.substring(7);
        } else {
            proxyType = Proxy.Type.HTTP;
            hostPort = proxyStr;
        }
        String[] parts = hostPort.split(":");
        String host = parts[0];
        int port = parts.length > 1 ? Integer.parseInt(parts[1]) : 80;
        return new Proxy(proxyType, new InetSocketAddress(host, port));
    }
}