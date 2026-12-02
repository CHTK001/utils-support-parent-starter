package com.chua.common.support.concurrent.dispatcher.message;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 死信门户：查看、重放与清理死信的唯一入口。
 * <p>
 * 底层存储由 {@link DeadLetterStore} 决定，默认 {@link InMemoryDeadLetterStore}；
 * 需要持久化或跨实例共享时，由实现方启动时调用 {@link #register(DeadLetterStore)} 替换。
 * 传输侧只负责把死信写入 {@link #store()}，门户不感知具体 MQ。
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class DeadLetterPortal {

    private static volatile DeadLetterStore store = new InMemoryDeadLetterStore();

    private DeadLetterPortal() {
    }

    /**
     * 当前死信存储。
     *
     * @return 死信存储
     */
    public static DeadLetterStore store() {
        return store;
    }

    /**
     * 替换死信存储（持久化实现或测试替身）。
     *
     * @param deadLetterStore 新存储，null 忽略
     */
    public static void register(DeadLetterStore deadLetterStore) {
        if (deadLetterStore != null) {
            store = deadLetterStore;
        }
    }

    /**
     * 分页查询死信。
     *
     * @param offset 起始下标
     * @param limit  数量
     * @return 死信列表
     */
    public static List<DeadLetterRecord> list(int offset, int limit) {
        return store.list(offset, limit);
    }

    /**
     * 按标识查询死信。
     *
     * @param id 死信标识
     * @return 死信记录
     */
    public static DeadLetterRecord find(String id) {
        return store.find(id);
    }

    /**
     * 死信总数。
     *
     * @return 数量
     */
    public static int count() {
        return store.count();
    }

    /**
     * 删除一条死信。
     *
     * @param id 死信标识
     * @return 是否删除成功
     */
    public static boolean purge(String id) {
        return store.remove(id);
    }

    /**
     * 清空死信。
     */
    public static void clear() {
        store.clear();
    }

    /**
     * 重放一条死信到原目的地；成功后从存储移除，失败保留以便再次重放。
     *
     * @param id       死信标识
     * @param template 目标队列模板
     * @return 发送结果
     */
    public static SendResult replay(String id, MessageQueueTemplate template) {
        DeadLetterRecord record = store.find(id);
        if (record == null) {
            return SendResult.failure("dlq:" + id, new IllegalArgumentException("死信不存在: " + id));
        }
        if (template == null) {
            return SendResult.failure(record.destination(), new IllegalArgumentException("重放需要 MessageQueueTemplate"));
        }
        Map<String, Object> headers = new LinkedHashMap<>(record.headers());
        headers.remove(DeadLetterTemplate.HEADER_RETRY_COUNT);
        headers.put(DeadLetterTemplate.HEADER_ORIGINAL_MESSAGE_ID, record.id());
        SendResult result = template.send(record.originalDestination(), record.payload(), headers);
        if (result.isSuccess()) {
            store.remove(id);
        }
        return result;
    }
}
