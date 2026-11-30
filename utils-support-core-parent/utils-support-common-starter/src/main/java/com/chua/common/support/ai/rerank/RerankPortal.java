package com.chua.common.support.ai.rerank;

import com.chua.common.support.spi.ServiceProvider;

import java.util.List;
import java.util.Set;

/**
 * 重排门户：重排能力的唯一取用入口。
 *
 * <p>业务侧不要直接依赖具体引擎，统一经本门户创建客户端或查询已注册引擎；
 * 引擎是否可用只看 SPI 注册，不在门户里写死模型名。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class RerankPortal {

    /**
     * 工具类禁止实例化。
     */
    private RerankPortal() {
    }

    /**
     * 创建重排客户端。
     *
     * @param setting 客户端配置
     * @return 重排客户端
     */
    public static RerankClient create(RerankClientSetting setting) {
        return RerankClient.create(setting);
    }

    /**
     * 创建指定引擎与模型的重排客户端。
     *
     * @param provider 引擎名
     * @param model    模型标识
     * @return 重排客户端
     */
    public static RerankClient create(String provider, String model) {
        return RerankClient.create(provider, model);
    }

    /**
     * 已注册的重排引擎（SPI 名称按框架口径为大写）。
     *
     * @return 引擎名集合
     */
    public static Set<String> providers() {
        return ServiceProvider.of(RerankClient.class).getExtensions();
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
     * 便捷重排：创建客户端、执行、关闭。
     *
     * @param provider  引擎名
     * @param model     模型标识
     * @param query     查询文本
     * @param documents 候选文档
     * @return 重排结果
     */
    public static List<RerankResult> rerank(String provider, String model, String query, List<String> documents) {
        try (RerankClient client = create(provider, model)) {
            return client.rerank(query, documents);
        }
    }
}
