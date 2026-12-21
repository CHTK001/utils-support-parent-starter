package com.chua.common.support.storage.change;

import java.time.Instant;

/**
 * 对象存储对象变化的不可变事件。
 *
 * <p>该事件由原生通知或轮询快照生成；轮询模式只能表示两个快照间观察到的结果，不承诺捕获中间的短命对象。</p>
 *
 * @param source    存储源标识（例如 bucket）
 * @param objectKey 完整对象 key
 * @param operation 变化类型
 * @param size      当前对象大小；删除事件为 -1
 * @param etag      当前 ETag；删除事件为 null
 * @param lastModified 当前对象修改时间；删除事件可为空
 * @param observedAt 本地观察时间
 */
public record ObjectChangeEvent(
        String source,
        String objectKey,
        Operation operation,
        long size,
        String etag,
        Instant lastModified,
        Instant observedAt) {

    /** 对象变化类型。 */
    public enum Operation {
        CREATED,
        MODIFIED,
        DELETED
    }

    /** 紧凑构造器负责校验必需字段并提供观察时间。 */
    public ObjectChangeEvent {
        if (objectKey == null || objectKey.isBlank()) {
            throw new IllegalArgumentException("objectKey 不能为空");
        }
        if (operation == null) {
            throw new IllegalArgumentException("operation 不能为空");
        }
        observedAt = observedAt == null ? Instant.now() : observedAt;
        if (operation == Operation.DELETED) {
            size = -1;
            etag = null;
            lastModified = null;
        }
    }
}
