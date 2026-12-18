package com.chua.travel.spi;

import javax.sql.DataSource;

/**
 * 捕获实现的可选扩展点：允许宿主注入已装配的 DataSource。
 *
 * <p>解决「捕获要重复填连接串和口令」的问题：宿主已有可用数据源（如 travel 引擎就在用），
 * 实现本接口的捕获器优先复用它，只有宿主没有数据源或调用方显式给了连接串时才自建连接。
 * 这样既不要求口令进请求体，也不会因为填错地址导致「启动了但零事件」。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public interface DataSourceAwareCapture {

    /**
     * 注入宿主数据源。
     *
     * @param dataSource 宿主数据源
     */
    void withDataSource(DataSource dataSource);
}
