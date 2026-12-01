package com.chua.common.support.network.server.websocket;

import com.chua.common.support.network.server.request.ServerRequest;

/**
 * WebSocket 升级处理器：由传输层在 {@code Upgrade: websocket} 握手前询问，
 * 命中后由处理器接管整条连接（不再进入主题分发）。
 *
 * <p>实现类同时实现 {@link com.chua.common.support.network.server.filter.ServerFilter}，
 * 以过滤器形式挂到 {@link com.chua.common.support.network.server.Server#addFilter} 上；
 * 传输层只按协议路径与启用状态选择处理器，不参与业务鉴权。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface WebSocketUpgradeHandler {

    /**
     * 判断是否接管该升级请求。
     *
     * @param request 升级请求
     * @return true 表示由本处理器接管
     */
    boolean supportsWebSocket(ServerRequest request);

    /**
     * 接管已升级的连接，直到对端关闭或处理器主动关闭。
     *
     * @param request 升级请求
     * @param session 已建立的 WebSocket 会话
     * @throws Exception 处理失败时抛出
     */
    void handleWebSocket(ServerRequest request, WebSocketSession session) throws Exception;
}
