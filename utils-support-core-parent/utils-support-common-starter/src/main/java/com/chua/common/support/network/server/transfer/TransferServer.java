package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.server.Server;

/**
 * 传输服务器。
 *
 * <p>支持传输语义的 {@link Server} 扩展：除基础服务器能力外，
 * 额外暴露其所服务的 {@link TransferConnector}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TransferServer extends Server {

    /**
     * 该服务器使用的传输连接器。
     *
     * @return 连接器实例
     */
    TransferConnector connector();
}
