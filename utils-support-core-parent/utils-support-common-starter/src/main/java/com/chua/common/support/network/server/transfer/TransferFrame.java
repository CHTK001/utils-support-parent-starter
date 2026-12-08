package com.chua.common.support.network.server.transfer;

import java.util.Map;
import java.util.Objects;

/**
 * 传输帧。
 *
 * <p>传输管线与协议转换连接器中流转的统一载体：帧类型、载荷与元数据。
 * 载荷为任意对象（协议转换连接器约定为 JSON 字节），协议字段
 * （{@code method} / {@code uri} / {@code contentType} / {@code headers} / 状态等）
 * 统一放 {@code metadata}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @param type     帧类型，见 {@link TransferFrame.Type}
 * @param payload  载荷（协议转换连接器约定为 JSON 字节数组）
 * @param metadata 元数据映射，不可变拷贝
 */
public record TransferFrame(Type type, Object payload, Map<String, Object> metadata) {

    /**
     * 帧类型。
     *
     * <p>传输管线与协议转换连接器中流转的帧类型：请求帧与响应帧用于
     * {@code 请求 → 目标} 与 {@code 目标 → 响应} 两个方向的转换；字节帧与消息帧
     * 用于承载原始二进制与语义消息。</p>
     */
    public enum Type {

        /**
         * 请求帧（进入传输管线的原始请求）。
         */
        REQUEST,

        /**
         * 响应帧（目标返回后还原的响应）。
         */
        RESPONSE,

        /**
         * 字节帧（原始字节数据）。
         */
        BYTES,

        /**
         * 消息帧（语义化消息）。
         */
        MESSAGE
    }

    /**
     * 两参数构造：元数据默认为空映射。
     *
     * @param type    帧类型
     * @param payload 载荷
     */
    public TransferFrame(Type type, Object payload) {
        this(type, payload, Map.of());
    }

    /**
     * 三参数构造：对元数据做防御性不可变拷贝。
     *
     * @param type     帧类型
     * @param payload  载荷
     * @param metadata 元数据；null 视为空映射
     */
    public TransferFrame {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof TransferFrame that)) {
            return false;
        }
        return type == that.type && Objects.equals(payload, that.payload) && Objects.equals(metadata, that.metadata);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, payload, metadata);
    }
}
