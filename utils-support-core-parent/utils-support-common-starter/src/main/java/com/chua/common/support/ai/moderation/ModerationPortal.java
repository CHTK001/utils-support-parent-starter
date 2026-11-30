package com.chua.common.support.ai.moderation;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Set;

/**
 * 内容审核门户：审核能力的唯一取用入口。
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class ModerationPortal {

    /**
     * 工具类禁止实例化。
     */
    private ModerationPortal() {
    }

    /**
     * 创建审核客户端。
     *
     * @param setting 客户端配置
     * @return 审核客户端
     */
    public static ModerationClient create(ModerationClientSetting setting) {
        return ModerationClient.create(setting);
    }

    /**
     * 创建指定引擎与模型的审核客户端。
     *
     * @param provider 引擎名
     * @param model    模型标识
     * @return 审核客户端
     */
    public static ModerationClient create(String provider, String model) {
        return ModerationClient.create(provider, model);
    }

    /**
     * 已注册的审核引擎（SPI 名称按框架口径为大写）。
     *
     * @return 引擎名集合
     */
    public static Set<String> providers() {
        return ServiceProvider.of(ModerationClient.class).getExtensions();
    }

    /**
     * 判断引擎是否已注册。
     *
     * @param provider 引擎名
     * @return true=可用
     */
    public static boolean available(String provider) {
        if (provider == null || provider.isBlank()) {
            return false;
        }
        return providers().stream().anyMatch(name -> name.equalsIgnoreCase(provider.trim()));
    }

    /**
     * 便捷审核：创建客户端、执行、关闭。
     *
     * @param provider 引擎名
     * @param model    模型标识
     * @param text     待审核文本
     * @return 审核结果
     */
    public static ModerationResult moderate(String provider, String model, String text) {
        try (ModerationClient client = create(provider, model)) {
            return client.moderate(text);
        }
    }
}
