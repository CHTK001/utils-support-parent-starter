package com.chua.common.support.concurrent.dispatcher.message;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 死信记录：一条进入死信通道的消息及其失败上下文。
 *
 * @param id                 死信记录标识
 * @param destination        死信目的地（{@code dlq:原目的地}）
 * @param originalDestination 原目的地
 * @param payload            消息体
 * @param headers            消息头（含失败原因/时间/重试次数等）
 * @param retryCount         已重试次数
 * @param failureReason      失败原因
 * @param failedAt           进入死信的时间
 * @param type               死信通道类型（分发器 SPI 名）
 * @author CH
 * @since 4.0.0.52
 */
public record DeadLetterRecord(
        String id,
        String destination,
        String originalDestination,
        byte[] payload,
        Map<String, Object> headers,
        int retryCount,
        String failureReason,
        LocalDateTime failedAt,
        String type) {

    /**
     * 紧凑构造器：集合与字节做防御性拷贝。
     */
    public DeadLetterRecord {
        headers = headers == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(headers));
        payload = payload == null ? new byte[0] : payload.clone();
    }

    /**
     * 负载的字符串形式（UTF-8）。
     *
     * @return 负载文本
     */
    public String payloadAsString() {
        return new String(payload, java.nio.charset.StandardCharsets.UTF_8);
    }
}
