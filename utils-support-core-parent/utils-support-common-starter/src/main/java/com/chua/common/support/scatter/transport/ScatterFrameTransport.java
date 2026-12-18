package com.chua.common.support.scatter.transport;

/**
 * scatter 帧传输 SPI。
 *
 * <p>scatter 的同步/推送/离网广播都只经本接口发帧，按节点 {@code protocol}
 * （{@code tcp} / {@code udp} / {@code kcp} …）取实现；核心不再硬编码传输方式。
 * 实现必须是「一请求一响应」语义（发送已签名帧，返回已签名响应帧）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ScatterFrameTransport extends AutoCloseable {

    /**
     * 发送一帧并等待响应帧。
     *
     * @param host          目标主机
     * @param port          目标端口
     * @param request       已签名的请求帧字节
     * @param timeoutMillis 超时毫秒
     * @return 已签名的响应帧字节
     * @throws Exception 发送/接收失败
     */
    byte[] exchange(String host, int port, byte[] request, long timeoutMillis) throws Exception;

    /**
     * 释放传输持有的资源（默认无状态）。
     */
    @Override
    default void close() {
        // 默认无状态，无需释放
    }
}
