package com.chua.datalake.support.stage.ai;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.spi.ServiceProvider;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 处理段的对话客户端注册表。
 *
 * <p>处理段是 utils 层的 SPI 实现，不允许依赖 Spring，因此宿主只能通过本类把
 * {@link ChatClient} 交进来：Spring 侧由 {@code DatalakeManageAutoConfiguration}
 * 按「{@code ChatClient} Bean → {@code ChatClientCatalog#getDefault()}」的顺序绑定，
 * 纯 Java 调用方直接在启动时 {@link #bind(ChatClient)} 即可。</p>
 *
 * <p>解析顺序：DSL 里 {@code client} 指定的命名客户端 → 绑定的默认客户端 →
 * SPI 目录（{@code ServiceProvider.of(ChatClient.class)}，失败返回 null）。
 * <b>SPI 只是兜底</b>：本仓 {@code ChatClient} 的实现（workbuddy / magpie / free-channel /
 * openai …）构造器都需要 {@code ChatClientSetting}（渠道凭据与地址），无参
 * {@code getExtension} 取不到，真正可用的实例来自宿主绑定的 Bean / 注册中心默认客户端。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class AiStageClients {

    /**
     * 按名登记的客户端（DSL 里 {@code {"client": "name"}} 取用）。
     */
    private static final Map<String, ChatClient> CLIENTS = new ConcurrentHashMap<>();

    /**
     * 缺省客户端，DSL 未指定 {@code client} 时使用。
     */
    private static volatile ChatClient defaultClient;

    private AiStageClients() {
    }

    /**
     * 绑定缺省客户端。
     *
     * @param client 对话客户端，null 等同于解绑
     */
    public static void bind(ChatClient client) {
        defaultClient = client;
    }

    /**
     * 按名绑定客户端。
     *
     * @param name   客户端名称（DSL 的 {@code client} 字段）
     * @param client 对话客户端
     */
    public static void bind(String name, ChatClient client) {
        if (name == null || name.isBlank() || client == null) {
            return;
        }
        CLIENTS.put(name.trim(), client);
    }

    /**
     * 清除全部绑定（宿主关闭或重配置时使用）。
     */
    public static void unbind() {
        defaultClient = null;
        CLIENTS.clear();
    }

    /**
     * 是否至少有一个可用的客户端。
     *
     * @return true 表示 AI 处理段可运行
     */
    public static boolean available() {
        return defaultClient != null || !CLIENTS.isEmpty() || spiClient(null) != null;
    }

    /**
     * 解析客户端。
     *
     * @param name DSL 里 {@code client} 指定的名称，可为空
     * @return 客户端；未装配返回 null（调用方必须 fail-closed）
     */
    public static ChatClient resolve(String name) {
        if (name != null && !name.isBlank()) {
            ChatClient named = CLIENTS.get(name.trim());
            if (named != null) {
                return named;
            }
        }
        ChatClient client = defaultClient;
        if (client != null) {
            return client;
        }
        return spiClient(name);
    }

    /**
     * 从 SPI 目录取客户端。
     *
     * <p>多数 {@code ChatClient} 实现需要渠道凭据、没有无参构造器，因此这里取不到
     * 属正常情况；异常与缺类都按「未装配」处理，不能让取用方启动失败。</p>
     *
     * @param name 客户端名称，可为空
     * @return 客户端或 null
     */
    private static ChatClient spiClient(String name) {
        try {
            ServiceProvider<ChatClient> provider = ServiceProvider.of(ChatClient.class);
            return name == null || name.isBlank()
                    ? provider.getExtension("")
                    : provider.getExtension(name.trim());
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }
}
