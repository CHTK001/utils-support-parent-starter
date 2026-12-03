package com.chua.common.support.network.server.io;

/**
 * 网络服务实现的传输家族。
 *
 * <p>决定解析器可以为其选择哪些后端：JDK 家族由 JVM 固定传输，只能报告；
 * Netty 家族可以选择框架自带的 native 传输。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum TransportFamily {

    /**
     * Netty / Vert.x 系实现：可选择 epoll / io_uring / kqueue / netty-nio。
     */
    NETTY,

    /**
     * JDK NIO Selector 实现：传输由 JVM 固定（Linux epoll、macOS kqueue、Windows select）。
     */
    JDK_NIO,

    /**
     * JDK AIO 实现：传输由 JVM 固定（Windows IOCP、Linux epoll）。
     */
    JDK_AIO,

    /**
     * JDK HttpServer 实现：传输由 JVM 内部 NIO 固定。
     */
    JDK_HTTP
}
