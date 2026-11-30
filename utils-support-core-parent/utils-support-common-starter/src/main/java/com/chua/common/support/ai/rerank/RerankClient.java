package com.chua.common.support.ai.rerank;

import com.chua.common.support.pool.PooledObjectClient;
import com.chua.common.support.spi.ServiceProvider;

import java.util.List;

/**
 * 重排（Rerank）客户端契约。
 *
 * <p>对「查询 + 候选文档」做交叉编码打分，把召回结果按相关性重排。与
 * {@code EmbeddingClient} 的双塔向量检索不同，重排模型同时读查询与文档，
 * 精度更高、开销更大，通常只对召回的 Top-K 再排一次。</p>
 *
 * <p>实现通过 SPI 按 provider 注册；调用方用 {@link #create(RerankClientSetting)}
 * 或 {@link #create(String, String)} 获取实例。模型与 provider 的解析由实现负责，
 * 本地 ONNX 与远程 HTTP 实现可以并存。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface RerankClient extends AutoCloseable, PooledObjectClient<RerankClient> {

    /**
     * 通过完整配置创建重排客户端。
     *
     * @param setting 客户端配置，必须包含 provider
     * @return 重排客户端
     */
    static RerankClient create(RerankClientSetting setting) {
        String provider = setting == null || setting.getProvider() == null
                ? "onnx" : setting.getProvider();
        return ServiceProvider.of(RerankClient.class).getNewExtension(provider, setting);
    }

    /**
     * 创建指定 provider 与模型的重排客户端。
     *
     * @param provider 引擎名，如 "bge"
     * @param model    模型标识，如 "bge-reranker-v2-m3"
     * @return 重排客户端
     */
    static RerankClient create(String provider, String model) {
        return create(RerankClientSetting.builder()
                .provider(provider)
                .model(model)
                .build());
    }

    /**
     * 设置 provider。
     *
     * @param provider 引擎名
     * @return 当前客户端
     */
    default RerankClient provider(String provider) {
        return this;
    }

    /**
     * 设置模型标识。
     *
     * @param model 模型标识
     * @return 当前客户端
     */
    default RerankClient model(String model) {
        return this;
    }

    /**
     * 设置最大输入长度（token）。
     *
     * @param maxLength 最大长度
     * @return 当前客户端
     */
    default RerankClient maxLength(int maxLength) {
        return this;
    }

    /**
     * 对候选文档重排。
     *
     * <p>返回结果按相关性从高到低排列，{@code index} 指向入参 {@code documents}
     * 的下标；实现不得改变文档内容。</p>
     *
     * @param query     查询文本
     * @param documents 候选文档，不能为 null
     * @return 重排结果，可能为空列表
     */
    List<RerankResult> rerank(String query, List<String> documents);

    /**
     * 重排并返回完整响应。
     *
     * @param query     查询文本
     * @param documents 候选文档
     * @return 重排响应
     */
    default RerankResponse rerankWithResponse(String query, List<String> documents) {
        List<RerankResult> results = rerank(query, documents);
        int total = documents == null ? 0 : documents.size();
        return new RerankResponse(results, total, null);
    }

    /**
     * 关闭客户端。默认无操作，由实现按需释放本地会话。
     */
    @Override
    default void close() {
    }
}
