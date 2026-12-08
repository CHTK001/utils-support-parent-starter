package com.chua.common.support.network.server.transfer;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 传输连接器契约。
 *
 * <p>实现对输入帧流执行转换并产出输出帧流。实现通过
 * {@code ServiceProvider.of(TransferConnector.class)} 按 {@code @Spi} 扩展名取用，
 * 默认实现 {@link HttpTransferConnector} 注册为 {@code http}。</p>
 *
 * <p>实现必须同时满足：{@code @Spi} 注解注册扩展名，并登记
 * {@code META-INF/extensions/com.chua.common.support.network.server.transfer.TransferConnector} 索引，
 * 缺一即不可能被 {@link ServiceProvider} 发现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TransferConnector {

    /**
     * 转换并传输帧流。
     *
     * @param context 传输上下文（包含源端、目标端与配置
     * @param frames  输入帧流
     * @return 输出帧流
     */
    Flux<TransferFrame> transfer(TransferContext context, Flux<TransferFrame> frames);

    /**
     * 单帧转换。
     *
     * @param context 传输上下文
     * @param frame   输入帧
     * @return 转换后的帧
     */
    default Mono<TransferFrame> transferOnce(TransferContext context, TransferFrame frame) {
        return transfer(context, Flux.just(frame)).next();
    }

    /**
     * 建立连接。
     *
     * @param context 传输上下文
     * @return 连接句柄
     */
    default TransferConnection connect(TransferContext context) {
        throw new UnsupportedOperationException(
                capability().name() + " connector does not support connect()");
    }

    /**
     * 断开连接。
     *
     * @param connection 连接句柄
     */
    default void disconnect(TransferConnection connection) {
        if (connection != null) {
            connection.close();
        }
    }

    /**
     * 连接器是否可用。
     *
     * @return true 表示可用
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * 当前传输状态。
     *
     * @return 状态快照，未实现时返回空状态
     */
    default TransferStatus status() {
        return TransferStatus.empty();
    }

    /**
     * 连接器能力描述。
     *
     * @return 能力描述
     */
    TransferCapability capability();
}
