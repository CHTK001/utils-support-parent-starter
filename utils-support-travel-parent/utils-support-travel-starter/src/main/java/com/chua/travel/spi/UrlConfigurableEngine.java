package com.chua.travel.spi;

/**
 * 需要连接参数的存储引擎扩展点：宿主按名取到实例后注入地址。
 *
 * <p>大多数引擎由宿主直接构造（JDBC 注入数据源、File 注入目录）；Redis 这类
 * 需要地址/连接池的实现经本接口接线。spring 装配层在 {@code plugin.travel.engine}
 * 指向此类实现时，用 {@code plugin.travel.url} 注入。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public interface UrlConfigurableEngine {

    /**
     * 注入连接地址。
     *
     * @param url 连接串（如 {@code redis://host:port}）
     * @return 当前引擎（链式，返回宽类型）
     */
    TimeRawEngine withUrl(String url);
}
