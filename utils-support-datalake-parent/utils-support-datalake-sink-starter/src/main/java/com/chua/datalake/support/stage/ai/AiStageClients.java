package com.chua.datalake.support.stage.ai;

import com.chua.common.support.ai.chat.ChatClient;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 处理段的对话客户端注册表（宿主交给 utils 的唯一入口）。
 *
 * <p>处理段是 utils 层的实现，不依赖 Spring，因此宿主只能通过本类把已装配好的
 * {@link ChatClient} 交进来：Spring 侧由 {@code AiStageChatClientBinder} 按
 * 「{@code ChatClient} Bean → {@code ChatClientCatalog#getDefault()}」绑定
 * （Bean 注入解耦，见 {@code DatalakeManageAutoConfiguration}），纯 Java 调用方
 * 直接 {@link #bind(ChatClient)} 即可。</p>
 *
 * <p><b>为什么不按 SPI 名取</b>：{@code ChatClient} 的 SPI 实现（workbuddy / magpie /
 * free-channel / openai …）构造器都需要 {@code ChatClientSetting}（渠道凭据与地址），
 * 无参 {@code getExtension} 取不到；SPI 提供的是「实现类」而不是「配好凭据的实例」，
 * 因此本类只认宿主绑定的实例，不做 SPI 兜底——取不到即视为未装配。</p>
 *
 * <p>解析顺序：DSL 里 {@code client} 指定的命名客户端 → 绑定的默认客户端 → null。</p>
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
     * 是否至少有一个宿主绑定的客户端。
     *
     * @return true 表示 AI 处理段可运行
     */
    public static boolean available() {
        return defaultClient != null || !CLIENTS.isEmpty();
    }

    /**
     * 解析客户端。
     *
     * @param name DSL 里 {@code client} 指定的名称，可为空
     * @return 客户端；宿主未绑定返回 null（调用方必须 fail-closed）
     */
    public static ChatClient resolve(String name) {
        if (name != null && !name.isBlank()) {
            ChatClient named = CLIENTS.get(name.trim());
            if (named != null) {
                return named;
            }
        }
        return defaultClient;
    }
}
