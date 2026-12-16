package com.chua.webrtc;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.webrtc.model.DefaultWebRtcSignalingRequest;
import com.chua.webrtc.model.WebRtcPeer;
import com.chua.webrtc.model.WebRtcSession;
import com.chua.webrtc.model.WebRtcSignalingRequest;
import com.chua.webrtc.model.WebRtcSignalingResponse;
import com.chua.webrtc.server.WebRtcServer;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WebRTC 门户测试：经 {@link WebRtcService} 公共入口与真实信令端口验证令牌与多 Peer 路由。
 */
class WebRtcPortalTest {

    @Test
    void sessionTokenRejectsMismatchedPeerAndWrongSecret() {
        WebRtcServer server = new WebRtcServer(ServerSetting.defaults());
        server.setSignalingToken("portal-secret-1234567890");
        String token = server.issueSessionToken("sess-1", "peer-a");
        assertTrue(server.verifySessionToken("sess-1", "peer-a", token));
        assertTrue(server.verifySessionToken("sess-1", null, token));
        assertFalse(server.verifySessionToken("sess-2", "peer-a", token));
        assertFalse(server.verifySessionToken("sess-1", "peer-b", token));
        assertFalse(server.verifySessionToken("sess-1", "peer-a", token + "x"));
        server.setSignalingToken("other-secret-xxxxxxxxxx");
        assertFalse(server.verifySessionToken("sess-1", "peer-a", token));
    }

    @Test
    void concurrentSignalingConnectionsAllRegister() throws Exception {
        int port = freePort();
        ServerSetting setting = ServerSetting.defaults();
        setting.setHost("127.0.0.1");
        setting.setPort(port);
        setting.setProtocol("WS");
        WebRtcServer server = new WebRtcServer(setting);
        server.setSignalingToken("real-secret-1234567890");
        server.start();
        try {
            awaitRunning(server);
            List<ProbeClient> clients = new ArrayList<>();
            // 服务端同会话 Peer 上限为 4（MAX_PEERS_PER_SESSION），并发断言必须落在上限内
            int total = 4;
            for (int i = 0; i < total; i++) {
                String peer = "peer-c" + i;
                String token = server.issueSessionToken("sess-conc", peer);
                clients.add(connect("ws://127.0.0.1:" + port + "/webrtc?sessionId=sess-conc&peerId="
                        + peer + "&token=" + token));
            }
            for (ProbeClient client : clients) {
                assertTrue(client.awaitOpen(5, TimeUnit.SECONDS));
            }
            awaitPeers(server, "sess-conc", 0, 1);
            // 每条连接发一帧 offer（非法 SDP 只验路由与 Peer 登记，不验媒体协商）
            for (int i = 0; i < clients.size(); i++) {
                clients.get(i).send("{\"sessionId\":\"sess-conc\",\"peerId\":\"peer-c" + i
                        + "\",\"type\":\"offer\",\"payload\":\"v=0 offer-" + i + "\"}");
            }
            awaitPeers(server, "sess-conc", total, 8);
            assertEquals(total, server.peers("sess-conc").size());
            // 第 5 个不同 peerId 应被上限拒绝，且不顶掉已有 Peer
            server.receiveSignaling("sess-conc",
                    new com.chua.webrtc.model.DefaultWebRtcSignalingRequest("offer", "v=0 over", "peer-c-over"));
            assertEquals(total, server.peers("sess-conc").size());
            for (ProbeClient client : clients) {
                client.closeQuietly();
            }
        } finally {
            server.stop();
        }
    }

    @Test
    void iceServersRoundTripThroughSetter() {
        WebRtcServer server = new WebRtcServer(ServerSetting.defaults());
        assertTrue(server.iceServers().isEmpty());
        List<WebRtcServer.IceServer> servers = List.of(
                new WebRtcServer.IceServer(List.of("stun:stun.example.com:3478"), null, null),
                new WebRtcServer.IceServer(List.of("turn:turn.example.com:3478"), "user", "pass"));
        server.setIceServers(servers);
        assertEquals(servers, server.iceServers());
        server.setIceServers(null);
        assertTrue(server.iceServers().isEmpty());
    }

    @Test
    void realSignalingAcceptsSessionTokenAndRoutesPeers() throws Exception {
        int port = freePort();
        ServerSetting setting = ServerSetting.defaults();
        setting.setHost("127.0.0.1");
        setting.setPort(port);
        setting.setProtocol("WS");
        WebRtcServer server = new WebRtcServer(setting);
        server.setSignalingToken("real-secret-1234567890");
        server.start();
        try {
            awaitRunning(server);
            String tokenA = server.issueSessionToken("sess-real", "peer-a");
            String tokenB = server.issueSessionToken("sess-real", "peer-b");

            // 带 sessionId 的正确短时令牌应完成握手
            ProbeClient clientA = connect(
                    "ws://127.0.0.1:" + port + "/webrtc?sessionId=sess-real&peerId=peer-a&token=" + tokenA);
            assertTrue(clientA.awaitOpen(5, TimeUnit.SECONDS));

            // 全局令牌直接冒用带 sessionId 的连接应被拒（403，连接未打开）
            ProbeClient impostor = connect(
                    "ws://127.0.0.1:" + port + "/webrtc?sessionId=sess-real&peerId=peer-a&token=real-secret-1234567890");
            assertFalse(impostor.awaitOpen(2, TimeUnit.SECONDS));
            impostor.closeQuietly();

            // 第二个 Peer 并存：offer 后会话应有 2 个 Peer
            clientA.send("{\"sessionId\":\"sess-real\",\"peerId\":\"peer-a\",\"type\":\"offer\",\"payload\":\"v=0 peer-a-offer\"}");
            ProbeClient clientB = connect(
                    "ws://127.0.0.1:" + port + "/webrtc?sessionId=sess-real&peerId=peer-b&token=" + tokenB);
            assertTrue(clientB.awaitOpen(5, TimeUnit.SECONDS));
            clientB.send("{\"sessionId\":\"sess-real\",\"peerId\":\"peer-b\",\"type\":\"offer\",\"payload\":\"v=0 peer-b-offer\"}");

            awaitPeers(server, "sess-real", 2, 5);
            List<WebRtcPeer> peers = server.peers("sess-real");
            List<String> ids = new ArrayList<>();
            for (WebRtcPeer peer : peers) {
                ids.add(peer.getId());
            }
            assertTrue(ids.contains("peer-a"));
            assertTrue(ids.contains("peer-b"));

            // 按 peerId 路由：回执只带目标 Peer 的 peerId，另一 Peer 不得收到
            WebRtcSignalingResponse ok = server.receiveSignaling("sess-real",
                    new DefaultWebRtcSignalingRequest("answer", "v=0 peer-b-answer", "peer-b"));
            assertEquals("ok", ok.type());
            assertEquals("peer-b", ok.peerId());
            assertTrue(ok.toJson().contains("\"peerId\":\"peer-b\""));
            // 非法 SDP 不得掀翻信令线程：紧接着的合法路由仍应正常返回
            WebRtcSignalingResponse afterBad = server.receiveSignaling("sess-real",
                    new DefaultWebRtcSignalingRequest("ice-candidate", "{}", "peer-a"));
            assertEquals("ok", afterBad.type());
            assertEquals("peer-a", afterBad.peerId());

            clientA.closeQuietly();
            clientB.closeQuietly();
        } finally {
            server.stop();
        }
    }

    private static void awaitRunning(WebRtcServer server) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (server.isRunning()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("WebRtcServer 未在期限内进入运行状态");
    }

    private static void awaitPeers(WebRtcServer server, String sessionId, int expected, long seconds)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(seconds);
        while (System.currentTimeMillis() < deadline) {
            if (server.peers(sessionId).size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("会话 Peer 数未达 " + expected + "，实际 " + server.peers(sessionId).size());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static ProbeClient connect(String uri) throws Exception {
        ProbeClient client = new ProbeClient(URI.create(uri));
        client.connectBlocking(5, TimeUnit.SECONDS);
        return client;
    }

    /**
     * 探针客户端：只记录打开状态与收到的文本帧。
     */
    private static final class ProbeClient extends WebSocketClient {

        private final List<String> messages = new CopyOnWriteArrayList<>();
        private volatile boolean opened;

        ProbeClient(URI uri) {
            super(uri);
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
            opened = true;
        }

        @Override
        public void onMessage(String message) {
            messages.add(message);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            opened = false;
        }

        @Override
        public void onError(Exception ex) {
            // 握手被拒时走这里，只记录不开门状态
        }

        boolean awaitOpen(long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.currentTimeMillis() + unit.toMillis(timeout);
            while (System.currentTimeMillis() < deadline) {
                if (opened && isOpen()) {
                    return true;
                }
                Thread.sleep(50);
            }
            return opened && isOpen();
        }

        boolean awaitMessageContaining(String text, long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.currentTimeMillis() + unit.toMillis(timeout);
            while (System.currentTimeMillis() < deadline) {
                if (hasMessageContaining(text)) {
                    return true;
                }
                Thread.sleep(50);
            }
            return hasMessageContaining(text);
        }

        boolean hasMessageContaining(String text) {
            return messages.stream().anyMatch(m -> m.contains(text));
        }

        void closeQuietly() {
            try {
                closeBlocking();
            } catch (Exception ignored) {
                try {
                    close();
                } catch (Exception ignored2) {
                    // 已关闭
                }
            }
        }
    }
}
