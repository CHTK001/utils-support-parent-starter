package com.chua.common.support.network.server.transfer;

/**
 * 传输连接句柄。
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TransferConnection extends AutoCloseable {

    /**
     * 连接标识。
     *
     * @return 连接 ID
     */
    String id();

    /**
     * 连接是否仍在打开状态。
     *
     * @return true 表示打开，false 表示已关闭
     */
    boolean isOpen();

    /**
     * 关闭连接。
     */
    void close();
}
