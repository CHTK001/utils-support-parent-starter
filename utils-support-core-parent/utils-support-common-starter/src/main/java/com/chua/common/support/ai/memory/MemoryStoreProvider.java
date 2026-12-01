package com.chua.common.support.ai.memory;


/**
 * 记忆存储 SPI 提供者
 *
 * <p>通过 SPI 机制注册自定义的 {@link MemoryStore} 实现。
 * 默认进程内存储不经过 SPI；调用方显式指定提供者名称后，
 * 可选数据库、Redis、向量数据库等适配器以支持持久化或语义检索。
 *
 * @author CH
 * @since 2026/07/16
 */
public interface MemoryStoreProvider {

    /**
     * 创建记忆存储实例
     *
     * @param config 记忆体配置
     * @return 记忆存储实例
     */
    MemoryStore create(MemoryConfig config);
}
