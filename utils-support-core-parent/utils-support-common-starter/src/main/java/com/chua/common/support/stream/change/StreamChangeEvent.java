package com.chua.common.support.stream.change;

import java.time.Instant;
import java.util.Map;

/** Redis Streams 等持久化事件流的单条事件。 */
public record StreamChangeEvent(String stream, String id, Map<String, String> fields, Instant observedAt) {

    /** 事件构造时复制字段，避免底层客户端复用可变 Map。 */
    public StreamChangeEvent {
        if (stream == null || stream.isBlank()) {
            throw new IllegalArgumentException("stream 不能为空");
        }
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("stream id 不能为空");
        }
        fields = fields == null ? Map.of() : Map.copyOf(fields);
        observedAt = observedAt == null ? Instant.now() : observedAt;
    }
}
