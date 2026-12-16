package com.chua.webrtc.model;

/**
 * 出站信令响应：Java 服务端发送到浏览器的 SDP / ICE 响应。
 *
 * @author CH
 * @since 4.0.0.50
 */
public interface WebRtcSignalingResponse {

    /**
     * 响应类型。
     *
     * @return 响应类型
     */
    String type();

    /**
     * 获取响应载荷。
     *
     * @return 载荷
     */
    String payload();

    /**
     * 获取响应所属 Peer 标识。
     *
     * @return Peer 标识，未设置时为 null
     */
    default String peerId() {
        return null;
    }

    /**
     * 将响应序列化为 JSON。
     *
     * @return JSON 字符串
     */
    String toJson();

    /**
     * 创建信令响应。
     *
     * @param type    类型
     * @param payload 载荷
     * @return 信令响应
     */
    static WebRtcSignalingResponse of(String type, String payload) {
        return new DefaultWebRtcSignalingResponse(type, payload);
    }

    /**
     * 创建带 Peer 标识的信令响应。
     *
     * @param type    类型
     * @param payload 载荷
     * @param peerId  响应所属 Peer 标识
     * @return 信令响应
     */
    static WebRtcSignalingResponse of(String type, String payload, String peerId) {
        return new DefaultWebRtcSignalingResponse(type, payload, peerId);
    }

    /**
     * 响应类型常量。
     */
    interface Type {
        /** 信令确认 */
        String OK = "ok";
        String OFFER = "offer";
        String ANSWER = "answer";
        /** 友情提示：会话停止/连接失败 */
        String ERROR = "error";
    }
}
