package com.chua.webrtc.server;

import com.chua.common.support.condition.Precondition;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonObject;
import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.webrtc.model.WebRtcSignalingRequest;
import com.chua.webrtc.model.WebRtcSignalingResponse;

import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import com.chua.common.support.utils.StringUtils;

/**
 * WebSocket 信令 Handler。
 *
 * <p>负责：
 * <ul>
 *   <li>WebSocket 握手升级（HTTP 101，含 Sec-WebSocket-Accept）</li>
 *   <li>帧收发（文本/二进制，兼容客户端 Mask）</li>
 *   <li>信令消息（offer/answer/ice-candidate）分发到 {@link WebRtcServer}</li>
 * </ul>
 * </p>
 *
 * @author CH
 * @since 4.0.0.50
 */
public class WebRtcSignalingHandler implements ServerHandler {

    /**
     * WebSocket 握手 GUID（RFC 6455）
     */
    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /**
     * 处理信令连接（占位用，实际连接由 {@link WebRtcServer} 接管）
     */
    @Override
    public void handle(ServerRequest request, ServerResponse response) {
        response.end();
    }

    /**
     * 处理 WebSocket 连接
     *
     * @param socket 已确认的 Socket 连接
     * @param server 对端的 WebRtcServer
     */
    public static void handleConnection(Socket socket, WebRtcServer server) {
        AtomicBoolean running = new AtomicBoolean(true);
        String sessionId = null;
        String peerId = null;
        try {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            String handshake = readHandshake(in);
            if (!isWebSocketUpgradeRequest(handshake)) {
                socket.close();
                return;
            }
            // 信令通道不经过 Spring 鉴权过滤器，必须在这里校验令牌；否则同网任何人可看屏/控键鼠
            String handshakeSessionId = queryParam(handshake, "sessionId");
            String handshakePeerId = queryParam(handshake, "peerId");
            if (!isAuthorized(handshake, handshakeSessionId, handshakePeerId, server)) {
                writeForbidden(out);
                socket.close();
                return;
            }
            writeHandshakeResponse(out, secWebSocketKey(handshake));

            // 优先用握手 query 的 sessionId/peerId；旧浏览器再从首帧补齐
            sessionId = handshakeSessionId;
            peerId = handshakePeerId;
            if (sessionId != null && !sessionId.isBlank()) {
                server.register(sessionId, peerId, socket);
            }
            byte[] frame;
            while (running.get()) {
                frame = readMessage(in, out);
                if (frame == null) {
                    break;
                }
                String message = new String(frame, StandardCharsets.UTF_8);
                if (message.isEmpty()) {
                    continue;
                }
                // 首帧补齐：旧浏览器未在握手里带 sessionId/peerId 时从 peerId 字段取会话
                if (sessionId == null || sessionId.isBlank()) {
                    sessionId = extractSessionId(message);
                    peerId = extractPeerId(message);
                    if (sessionId != null && !sessionId.isBlank()) {
                        // 旧浏览器只带全局令牌时已在握手放行；此处只做路由登记
                        server.register(sessionId, peerId, socket);
                    }
                } else if (peerId == null || peerId.isBlank()) {
                    peerId = extractPeerId(message);
                    if (peerId != null && !peerId.isBlank()) {
                        server.register(sessionId, peerId, socket);
                    }
                }
                onMessage(socket, server, sessionId != null && !sessionId.isBlank() ? sessionId : "session-0", message, running);
            }
        } catch (Exception e) {
            // 忽略
        } finally {
            if (sessionId != null && !sessionId.isBlank()) {
                server.unregister(sessionId, peerId, socket);
            }
            try {
                socket.close();
            } catch (Exception ignored) {
                // ignore
            }
        }
    }

    /**
     * 校验信令令牌：优先会话级短时令牌，其次全局令牌（旧用法兼容）。
     *
     * <p>服务端未配置全局令牌时一律拒绝（与 spring 层 fail-closed 同口径）；
     * 带 {@code sessionId} 时先按会话令牌校验，通过后不再接受全局令牌冒用其他会话。</p>
     *
     * @param handshake         握手请求
     * @param handshakeSessionId 握手 query 里的 sessionId，可为空
     * @param handshakePeerId   握手 query 里的 peerId，可为空
     * @param server            WebRtcServer
     * @return true 表示通过
     */
    static boolean isAuthorized(String handshake, String handshakeSessionId, String handshakePeerId, WebRtcServer server) {
        String expected = server.getSignalingToken();
        if (StringUtils.isEmpty(expected)) {
            return false;
        }
        String actual = queryParam(handshake, "token");
        if (actual == null || actual.isBlank()) {
            return false;
        }
        if (handshakeSessionId != null && !handshakeSessionId.isBlank()) {
            // 带 sessionId 时只认会话级短时令牌：全局令牌不再直接放行任意会话
            return server.verifySessionToken(handshakeSessionId, handshakePeerId, actual);
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 从握手请求行里取查询参数。
     *
     * @param handshake 握手请求
     * @param name      参数名
     * @return 参数值；不存在时为 null
     */
    private static String queryParam(String handshake, String name) {
        int lineEnd = handshake.indexOf("\r\n");
        String requestLine = lineEnd > 0 ? handshake.substring(0, lineEnd) : handshake;
        int queryStart = requestLine.indexOf('?');
        if (queryStart < 0) {
            return null;
        }
        int space = requestLine.indexOf(' ', queryStart);
        String query = space > 0 ? requestLine.substring(queryStart + 1, space) : requestLine.substring(queryStart + 1);
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && name.equals(part.substring(0, eq))) {
                return java.net.URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /**
     * 回写 403（令牌不匹配）。
     *
     * @param out 输出流
     * @throws Exception 写出失败
     */
    private static void writeForbidden(OutputStream out) throws Exception {
        String response = "HTTP/1.1 403 Forbidden\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    /**
     * 处理接收到的 WebSocket Frame
     */
    private static void onMessage(Socket socket, WebRtcServer server, String sessionId, String message, AtomicBoolean running) {
        running.set(false);
        try {
            if (message.isEmpty()) {
                running.set(true);
                return;
            }
            WebRtcSignalingRequest request = WebRtcSignalingRequest.of(message);
            WebRtcSignalingResponse response = server.receiveSignaling(sessionId, request);
            writeFrame(socket, response.toJson());
            running.set(true);
        } catch (Throwable e) {
            // receiveSignaling 内部已吞原生 Error；此处再兜一层，
            // 保证单条坏帧（如非法 JSON、Peer 上限）不掀翻整条信令连接，
            // OutOfMemoryError 这类致命错误仍向上抛。
            if (e instanceof OutOfMemoryError) {
                throw (OutOfMemoryError) e;
            }
            running.set(true);
        }
    }

    private static boolean isWebSocketUpgradeRequest(String request) {
        if (request == null || request.isBlank()) {
            return false;
        }
        boolean upgrade = false;
        boolean connection = false;
        for (String line : request.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx <= 0) {
                continue;
            }
            String name = line.substring(0, idx).trim();
            String value = line.substring(idx + 1).trim();
            if ("Upgrade".equalsIgnoreCase(name) && value.equalsIgnoreCase("websocket")) {
                upgrade = true;
            }
            if ("Connection".equalsIgnoreCase(name)) {
                for (String token : value.split(",")) {
                    if ("upgrade".equalsIgnoreCase(token.trim())) {
                        connection = true;
                        break;
                    }
                }
            }
        }
        return upgrade && connection;
    }

    /**
     * 回写 101 握手响应（必须携带 Sec-WebSocket-Accept，否则浏览器会拒绝连接）
     *
     * @param out 输出流
     * @param key 客户端 Sec-WebSocket-Key
     * @throws Exception 写出失败
     */
    private static void writeHandshakeResponse(OutputStream out, String key) throws Exception {
        StringBuilder sb = new StringBuilder("HTTP/1.1 101 Switching Protocols\r\n");
        sb.append("Upgrade: websocket\r\n");
        sb.append("Connection: Upgrade\r\n");
        if (StringUtils.isNotEmpty(key)) {
            sb.append("Sec-WebSocket-Accept: ").append(acceptKey(key)).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    /**
     * 计算 Sec-WebSocket-Accept
     *
     * @param key 客户端 Sec-WebSocket-Key
     * @return Base64(SHA1(key + GUID))
     * @throws Exception 摘要算法不可用
     */
    private static String acceptKey(String key) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        byte[] sha1 = digest.digest((key + WEBSOCKET_GUID).getBytes(StandardCharsets.US_ASCII));
        return Base64.getEncoder().encodeToString(sha1);
    }

    /**
     * 从握手请求中提取 Sec-WebSocket-Key
     *
     * @param handshake 握手请求文本
     * @return 客户端 Key，未找到时为 null
     */
    private static String secWebSocketKey(String handshake) {
        for (String line : handshake.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && "Sec-WebSocket-Key".equalsIgnoreCase(line.substring(0, idx).trim())) {
                return line.substring(idx + 1).trim();
            }
        }
        return null;
    }

    private static String readHandshake(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[1024];
        int read = in.read(buf);
        while (read > 0) {
            int take = Math.min(read, 16384 - sb.length());
            sb.append(new String(buf, 0, take, StandardCharsets.ISO_8859_1));
            if (sb.indexOf("\r\n\r\n") != -1 || sb.length() >= 16384) {
                break;
            }
            read = in.read(buf);
        }
        return sb.toString();
    }

    /**
     * 读取 WebSocket 数据帧（兼容客户端 Mask，并处理 ping/pong/close 控制帧）
     *
     * @param in  输入流
     * @param out 输出流（用于回复 pong）
     * @return 数据帧载荷；close 帧返回 null；控制帧返回空数组
     */
    private static byte[] readFrame(InputStream in, OutputStream out) throws Exception {
        int head = in.read();
        if (head < 0) {
            return null;
        }
        boolean fin = (head & 0x80) != 0;
        int opcode = head & 0x0f;
        int second = in.read();
        if (second < 0) {
            return null;
        }
        // RFC 6455：第二字节最高位是 Mask，低 7 位是长度编码
        long len = second & 0x7f;
        boolean masked = (second & 0x80) != 0;
        // WebSocket 扩展长度解析，数值为协议约定
        if (len == 126) {
            len = ((long) in.read() << 8) | in.read();
        } else if (len == 127) {
            len = ((long) in.read() << 56) | ((long) in.read() << 48) | ((long) in.read() << 40)
                    | ((long) in.read() << 32) | ((long) in.read() << 24) | ((long) in.read() << 16)
                    | ((long) in.read() << 8) | in.read();
        }
        if (len < 0) {
            throw new IllegalArgumentException("Invalid WebSocket frame length: " + len);
        }
        byte[] mask = null;
        if (masked) {
            mask = new byte[4];
            readFully(in, mask);
        }
        // 信令帧只承载 SDP/ICE 文本，超过 1 MiB 一律拒绝，避免大 body 占内存
        if (len > 1024 * 1024) {
            throw new IllegalArgumentException("WebSocket frame too large: " + len);
        }
        byte[] payload = new byte[(int) len];
        readFully(in, payload);
        if (masked) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i % 4];
            }
        }
        switch (opcode) {
            case 0x8:
                // close
                return null;
            case 0x9:
                // ping → pong
                writeControlFrame(out, 0xA, payload);
                return new byte[0];
            case 0xA:
                // pong
                return new byte[0];
            case 0x1:
            case 0x2:
                return payload;
            case 0x0:
                // 续片帧：回填到连接级重组缓冲，由 readMessage 在 FIN 时拼齐下发
                return payload;
            default:
                // 未知 opcode：丢弃该帧，不当数据下发
                return new byte[0];
        }
    }

    /**
     * 读取一条完整 WebSocket 消息（含分片重组）。
     *
     * <p>首片 FIN=0 时进入重组：持续读续片（opcode 0x0）直至 FIN，
     * ping/pong 控制帧在 {@link #readFrame} 内已处理、不计入消息体；
     * 总长超过 1 MiB 直接抛错断开。返回 null 表示连接关闭。</p>
     *
     * @param in  输入流
     * @param out 输出流（用于回复 pong）
     * @return 完整消息载荷；close 帧返回 null
     * @throws Exception 读取失败
     */
    static byte[] readMessage(InputStream in, OutputStream out) throws Exception {
        java.io.ByteArrayOutputStream assembled = null;
        while (true) {
            int head = in.read();
            if (head < 0) {
                return assembled == null ? null : assembled.toByteArray();
            }
            boolean fin = (head & 0x80) != 0;
            int opcode = head & 0x0f;
            int second = in.read();
            if (second < 0) {
                return null;
            }
            long len = second & 0x7f;
            boolean masked = (second & 0x80) != 0;
            if (len == 126) {
                len = ((long) in.read() << 8) | in.read();
            } else if (len == 127) {
                len = ((long) in.read() << 56) | ((long) in.read() << 48) | ((long) in.read() << 40)
                        | ((long) in.read() << 32) | ((long) in.read() << 24) | ((long) in.read() << 16)
                        | ((long) in.read() << 8) | in.read();
            }
            if (len < 0) {
                throw new IllegalArgumentException("Invalid WebSocket frame length: " + len);
            }
            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                readFully(in, mask);
            }
            if (len > 1024 * 1024) {
                throw new IllegalArgumentException("WebSocket frame too large: " + len);
            }
            byte[] payload = new byte[(int) len];
            readFully(in, payload);
            if (masked) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i % 4];
                }
            }
            if (opcode == 0x8) {
                return null;
            }
            if (opcode == 0x9) {
                writeControlFrame(out, 0xA, payload);
                continue;
            }
            if (opcode == 0xA) {
                continue;
            }
            if (opcode == 0x1 || opcode == 0x2) {
                if (fin) {
                    if (assembled == null) {
                        return payload;
                    }
                    assembled.write(payload, 0, payload.length);
                    return assembled.toByteArray();
                }
                assembled = new java.io.ByteArrayOutputStream();
                assembled.write(payload, 0, payload.length);
                continue;
            }
            if (opcode == 0x0) {
                if (assembled == null) {
                    continue;
                }
                assembled.write(payload, 0, payload.length);
                if (assembled.size() > 1024 * 1024) {
                    throw new IllegalArgumentException("WebSocket message too large: " + assembled.size());
                }
                if (fin) {
                    return assembled.toByteArray();
                }
                continue;
            }
            // 未知 opcode 丢弃
        }
    }

    /**
     * 从 InputStream 定长读取
     */
    private static void readFully(InputStream in, byte[] buf) throws Exception {
        int total = 0;
        while (total < buf.length) {
            int readCount = in.read(buf, total, buf.length - total);
            if (readCount < 0) {
                throw new EOFException("End of stream");
            }
            total += readCount;
        }
    }

    /**
     * 写入 WebSocket 数据帧（服务端不 Mask）
     *
     * <p>同一 Socket 可能被信令线程与 WebRTC 回调线程同时写入，
     * 因此以 Socket 为锁串行化，避免帧交错。</p>
     *
     * @param socket  Socket
     * @param message 文本消息
     * @throws Exception 写出失败
     */
    public static void writeFrame(Socket socket, String message) throws Exception {
        synchronized (socket) {
            byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
            writeFrame(socket.getOutputStream(), 0x1, bytes);
        }
    }

    /**
     * 写入控制帧（ping/pong）
     *
     * @param out     输出流
     * @param opcode  操作码
     * @param payload 载荷
     * @throws Exception 写出失败
     */
    private static void writeControlFrame(OutputStream out, int opcode, byte[] payload) throws Exception {
        synchronized (out) {
            writeFrame(out, opcode, payload);
        }
    }

    /**
     * 写出一个完整 WebSocket 帧（FIN=1）
     *
     * @param out     输出流
     * @param opcode  操作码（0x1 文本 / 0x2 二进制 / 0xA pong）
     * @param payload 载荷
     * @throws Exception 写出失败
     */
    private static void writeFrame(OutputStream out, int opcode, byte[] payload) throws Exception {
        int len = payload.length;
        int headerLen = len <= 125 ? 2 : (len <= 65535 ? 4 : 10);
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(headerLen + len);
        buffer.put((byte) (0x80 | opcode));
        // WebSocket 帧扩展长度字面量，数值为协议约定
        if (len <= 125) {
            buffer.put((byte) len);
        } else if (len <= 65535) {
            buffer.put((byte) 126);
            buffer.put((byte) (len >> 8));
            buffer.put((byte) (len & 0xFF));
        } else {
            buffer.put((byte) 127);
            buffer.putLong(len);
        }
        buffer.put(payload);
        out.write(buffer.array(), 0, buffer.position());
        out.flush();
    }

    private static String extractPeerId(String message) {
        return Precondition.tryGet(() -> {
            JsonObject json = Json.fromJson(message, JsonObject.class);
            if (json == null || !json.containsKey("peerId")) {
                return null;
            }
            return String.valueOf(json.get("peerId"));
        }).orElseGet(e -> null);
    }

    /**
     * 从首帧提取 sessionId（新协议）；旧浏览器只带 peerId 时返回该 peerId 作为会话兜底。
     *
     * @param message 首帧 JSON
     * @return 会话 ID，未提取到时为 null
     */
    private static String extractSessionId(String message) {
        return Precondition.tryGet(() -> {
            JsonObject json = Json.fromJson(message, JsonObject.class);
            if (json == null) {
                return null;
            }
            if (json.containsKey("sessionId")) {
                return String.valueOf(json.get("sessionId"));
            }
            if (json.containsKey("peerId")) {
                return String.valueOf(json.get("peerId"));
            }
            return null;
        }).orElseGet(e -> null);
    }
}
