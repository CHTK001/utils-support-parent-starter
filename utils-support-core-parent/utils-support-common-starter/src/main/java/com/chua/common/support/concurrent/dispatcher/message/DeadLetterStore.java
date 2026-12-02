package com.chua.common.support.concurrent.dispatcher.message;

import java.util.List;

/**
 * 死信存储契约。
 * <p>
 * 门户（{@link DeadLetterPortal}）只依赖本接口；默认内存实现满足单机查看与重放，
 * 需要持久化时由实现方提供（如基于 Jdbc/Redis 的存储）并通过
 * {@link DeadLetterPortal#register(DeadLetterStore)} 替换。
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface DeadLetterStore {

    /**
     * 保存一条死信。
     *
     * @param record 死信记录
     */
    void save(DeadLetterRecord record);

    /**
     * 分页查询，按进入死信时间倒序。
     *
     * @param offset 起始下标
     * @param limit  数量
     * @return 死信列表
     */
    List<DeadLetterRecord> list(int offset, int limit);

    /**
     * 按标识查询。
     *
     * @param id 死信标识
     * @return 死信记录，不存在返回 null
     */
    DeadLetterRecord find(String id);

    /**
     * 删除一条死信。
     *
     * @param id 死信标识
     * @return 是否删除成功
     */
    boolean remove(String id);

    /**
     * 清空全部死信。
     */
    void clear();

    /**
     * 当前死信总数。
     *
     * @return 数量
     */
    int count();
}
