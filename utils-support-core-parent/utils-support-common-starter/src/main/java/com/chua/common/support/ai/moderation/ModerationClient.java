package com.chua.common.support.ai.moderation;

import com.chua.common.support.spi.ServiceProvider;

/**
 * 内容审核客户端契约。
 *
 * <p>文本审核返回分类得分与是否命中；图片审核由实现按需提供，不支持时明确抛
 * {@link UnsupportedOperationException}，不得静默返回「通过」。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface ModerationClient extends AutoCloseable {

    /**
     * 通过完整配置创建审核客户端。
     *
     * @param setting 客户端配置
     * @return 审核客户端
     */
    static ModerationClient create(ModerationClientSetting setting) {
        String provider = setting == null || setting.getProvider() == null
                ? "toxic-bert" : setting.getProvider();
        return ServiceProvider.of(ModerationClient.class).getNewExtension(provider, setting);
    }

    /**
     * 创建指定引擎与模型的审核客户端。
     *
     * @param provider 引擎名
     * @param model    模型标识
     * @return 审核客户端
     */
    static ModerationClient create(String provider, String model) {
        return create(ModerationClientSetting.builder()
                .provider(provider)
                .model(model)
                .build());
    }

    /**
     * 设置模型标识。
     *
     * @param model 模型标识
     * @return 当前客户端
     */
    default ModerationClient model(String model) {
        return this;
    }

    /**
     * 设置命中阈值。
     *
     * @param threshold 阈值 [0,1]
     * @return 当前客户端
     */
    default ModerationClient threshold(double threshold) {
        return this;
    }

    /**
     * 审核文本。
     *
     * @param text 待审核文本
     * @return 审核结果
     */
    ModerationResult moderate(String text);

    /**
     * 审核图片。
     *
     * @param image 图片字节
     * @return 审核结果
     */
    default ModerationResult moderateImage(byte[] image) {
        throw new UnsupportedOperationException("当前审核引擎不支持图片审核");
    }

    /**
     * 关闭客户端。
     */
    @Override
    default void close() {
    }
}
