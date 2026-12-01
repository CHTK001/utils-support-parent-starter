package com.chua.common.support.network.server.websocket;

import java.io.IOException;

/**
 * WebSocket 会话：升级完成后由传输层交给协议处理器收发消息。
 *
 * <p>会话只在当前连接内有效，关闭后所有读写都返回失败。文本与二进制消息统一按
 * UTF-8 文本读取（Responses 等 JSON 协议只用文本帧）；ping/pong 与 close 由传输层
 * 自动处理，处理器看不到控制帧。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface WebSocketSession extends AutoCloseable {

    /**
     * 获取升级请求的完整 URI（含查询参数）。
     *
     * @return 请求 URI
     */
    String getUri();

    /**
     * 读取升级请求头。
     *
     * @param name 请求头名称
     * @return 请求头值；不存在时返回 null
     */
    String getHeader(String name);

    /**
     * 发送一条文本消息。
     *
     * @param text 文本内容
     * @throws IOException 连接已关闭或写出失败时抛出
     */
    void sendText(String text) throws IOException;

    /**
     * 阻塞读取下一条文本消息。
     *
     * @return 消息文本；对端关闭连接时返回 null
     * @throws IOException 读取失败时抛出
     */
    String readText() throws IOException;

    /**
     * 判断连接是否仍可读写。
     *
     * @return true 表示连接仍打开
     */
    boolean isOpen();

    /**
     * 发送关闭帧并结束会话。
     *
     * @param reason 关闭原因
     */
    void close(String reason);

    /**
     * 以 normal 原因关闭会话。
     */
    @Override
    default void close() {
        close("normal");
    }
}
