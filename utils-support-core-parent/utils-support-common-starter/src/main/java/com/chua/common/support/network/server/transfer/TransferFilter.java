package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.server.filter.ReactiveServerFilter;
import com.chua.common.support.network.server.filter.ServerFilter;

/**
 * 传输过滤器。
 *
 * <p>将服务器过滤器链接入传输语义的适配器：过滤器的顺序与路径匹配
 * 交由 {@link ServerFilter} / {@link ReactiveServerFilter} 的既有默认实现，
 * 本接口仅补充 {@link #connector()} 以暴露过滤器所用连接器。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TransferFilter extends ServerFilter, ReactiveServerFilter {

    /**
     * 该过滤器使用的传输连接器。
     *
     * @return 连接器实例
     */
    TransferConnector connector();

    @Override
    default String supportPath() {
        return null;
    }

    @Override
    default int getOrder() {
        return 100;
    }
}
