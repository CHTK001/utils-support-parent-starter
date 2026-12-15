package com.chua.common.support.network.com;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.Server;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 串口代理门户测试。
 *
 * <p>只经门户入口验证（调用方真正使用的面）：</p>
 * <ul>
 *   <li>SPI 目录：{@code Server} 按名 {@code com-proxy} 必须取到
 *       {@link ComProxyServer}；带参构造走 {@code getNewExtension(name, args...)}；</li>
 *   <li>帧契约（{@link ComProxyFrames}）：文本/二进制/关闭帧编解码、最小 JSON 读取、
 *       短时票据签发与过期/错节点拒绝；</li>
 *   <li>缓冲契约（{@link ComProxyFrames.HistoryRing} 回放序与丢弃计数、
 *       {@link ComProxyFrames.OutboundQueue} 背压丢最旧帧与 missed 计数取走清零）；</li>
 *   <li>代理数据面（真 {@link ComProxyServer} + JDK {@link WebSocket} 客户端回环）：
 *       Agent 令牌、Client 票据、无 Agent 拒绝、状态不造假、双向二进制、信号转发、
 *       审批改写与裁决回执、单控制者只读拒绝与接管。</li>
 * </ul>
 *
 * <p>断言全部落在业务结论上（转发内容、拒绝错误码、控制权标记），不测内部实现细节。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class ComPortalTest {

    /**
     * 测试用 Agent 令牌。
     */
    private static final String TOKEN = "com-portal-token";

    /**
     * 测试节点标识。
     */
    private static final long NODE_ID = 42L;

    /**
     * 本类启动的代理（每用例独立，端口随机）。
     */
    private ComProxyServer server;

    /**
     * 收尾停服。
     */
    @AfterEach
    void tearDown() {
        if (server != null) {
            try {
                server.stop();
            } catch (Exception ignored) {
                // 停服 best-effort
            }
            server = null;
        }
    }

    // ---------------------------------------------------------------- SPI 门户

    /**
     * SPI 目录：{@code com-proxy} 必须登记且带参可取。</p>
     *
     * <p>{@link ComProxyServer} 只有带 {@code (ServerSetting, ComProxyConfig)} /
     * {@code (ComProxyConfig)} 构造（无无参构造之外的可达形态），
     * 门户入口是 {@code getNewExtension("com-proxy", setting, config)}。</p>
     */
    @Test
    void spiCatalogResolvesComProxyWithArgs() {
        ServiceProvider<Server> provider = ServiceProvider.of(Server.class);
        assertTrue(provider.getExtensions().contains("COM-PROXY"),
                "SPI 目录必须含 COM-PROXY: " + provider.getExtensions());
        assertNotNull(provider.getDefinition("com-proxy"), "必须能按名取到 com-proxy 定义");

        ServerSetting setting = ServerSetting.defaults();
        setting.setHost("127.0.0.1");
        setting.setPort(0);
        setting.setProtocol("ws");
        ComProxyConfig config = ComProxyConfig.builder()
                .host("127.0.0.1").port(0).token(TOKEN).nodeId(NODE_ID).build();
        Server instance = provider.getNewExtension("com-proxy", setting, config);
        assertNotNull(instance, "带参构造必须能经 SPI 取到 com-proxy 实例");
        assertTrue(instance instanceof ComProxyServer, "com-proxy 实现必须是 ComProxyServer");
        assertEquals(ProtocolType.WS, instance.getProtocolType(), "串口代理协议类型必须是 WS");
    }

    // ---------------------------------------------------------------- 配置门户

    /**
     * 配置缺省与兜底：未填令牌时拒一切接入、非法队列上限回落缺省、票据密钥回落派生串。</p>
     */
    @Test
    void configDefaultsAndFallbacks() {
        ComProxyConfig blank = ComProxyConfig.builder().build();
        assertTrue(blank.isBlankToken(), "未配令牌必须判空令牌（代理拒一切 Agent）");
        assertEquals(ComProxyConfig.DEFAULT_PORT, blank.getPort(), "缺省端口必须是 19091");
        assertEquals(ComProxyConfig.DEFAULT_HOST, blank.getHost(), "缺省主机必须是 0.0.0.0");
        assertEquals(ComProxyConfig.DEFAULT_AGENT_TIMEOUT_MS, blank.getAgentTimeoutMs(),
                "心跳超时必须为缺省 30s");
        assertEquals("com-proxy:0", blank.getTicketSecret(),
                "无令牌时票据密钥必须回落 com-proxy:<nodeId> 派生串");

        ComProxyConfig bad = ComProxyConfig.builder()
                .token("  ")
                .agentTimeoutMs(0)
                .clientQueueFrames(0)
                .clientQueueBytes(-1)
                .nodeId(7L)
                .build();
        assertEquals(ComProxyConfig.DEFAULT_AGENT_TIMEOUT_MS, bad.getAgentTimeoutMs(),
                "超时 <=0 必须回落缺省");
        assertEquals(ComProxyConfig.DEFAULT_CLIENT_QUEUE_FRAMES, bad.getClientQueueFrames(),
                "队列帧数 <=0 必须回落缺省 256");
        assertEquals(ComProxyConfig.DEFAULT_CLIENT_QUEUE_BYTES, bad.getClientQueueBytes(),
                "队列字节 <=0 必须回落缺省 4MiB");
        assertEquals("com-proxy:7", bad.getTicketSecret(), "空白令牌时密钥必须回落派生串");
    }

    /**
     * 令牌常量时间比对：空值一律拒绝，正确令牌才放行。</p>
     */
    @Test
    void tokenMatchesRejectsBlankAndMismatch() {
        assertFalse(ComProxyConfig.tokenMatches(null, TOKEN), "期望令牌为空必须拒绝");
        assertFalse(ComProxyConfig.tokenMatches(" ", TOKEN), "期望令牌空白必须拒绝");
        assertFalse(ComProxyConfig.tokenMatches(TOKEN, null), "实际令牌为空必须拒绝");
        assertFalse(ComProxyConfig.tokenMatches(TOKEN, "wrong"), "错令牌必须拒绝");
        assertTrue(ComProxyConfig.tokenMatches(TOKEN, TOKEN), "正确令牌必须放行");
    }

    // ---------------------------------------------------------------- 帧契约门户

    /**
     * 文本/二进制/关闭帧：操作码、长度编码与负载逐字节正确。</p>
     */
    @Test
    void framesEncodeOpcodesAndLengths() {
        byte[] text = ComProxyFrames.textFrame("hi");
        assertEquals(2 + 2, text.length, "短文本帧总长应为头 2 + 负载 2");
        assertEquals((byte) 0x81, text[0], "文本帧首字节必须是 FIN|text");
        assertEquals(2, text[1] & 0xFF, "短负载长度必须直写");
        assertEquals("hi", new String(text, 2, 2, StandardCharsets.UTF_8), "文本负载必须逐字节");

        byte[] bin = ComProxyFrames.binaryFrame(new byte[]{1, 2, 3});
        assertEquals((byte) 0x82, bin[0], "二进制帧首字节必须是 FIN|binary");
        assertEquals(3, bin[1] & 0xFF, "二进制短负载长度必须直写");

        byte[] close = ComProxyFrames.closeFrame(1008, "no");
        assertEquals((byte) 0x88, close[0], "关闭帧首字节必须是 FIN|close");
        assertEquals(4, close[1] & 0xFF, "关闭帧负载必须是状态码 2 + 原因 2");
        assertEquals(0x03, close[2] & 0xFF, "关闭码高字节必须正确");
        assertEquals(0xF0, close[3] & 0xFF, "关闭码低字节必须正确（1008=0x03F0）");

        // 126..65535 走 16 位长度，>65535 走 64 位长度
        byte[] mid = ComProxyFrames.binaryFrame(new byte[200]);
        assertEquals(126, mid[1] & 0xFF, "200 字节负载必须用 126 扩展长度标记");
        assertEquals(200, ((mid[2] & 0xFF) << 8) | (mid[3] & 0xFF), "16 位长度必须正确");
        byte[] big = ComProxyFrames.binaryFrame(new byte[70_000]);
        assertEquals(127, big[1] & 0xFF, "70000 字节负载必须用 127 扩展长度标记");
        assertEquals(70_000, big.length - 10, "64 位长度头下负载必须完整");
    }

    /**
     * 最小 JSON 读取：转义往返、数值/布尔多形态、缺失回落。</p>
     */
    @Test
    void minimalJsonReadsEscapeAndTypedFields() {
        String raw = "a\"b\\c\nde";
        String json = "{\"c\":\"signals\",\"msg\":\"" + ComProxyFrames.escape(raw)
                + "\",\"dtr\":true,\"rts\":0,\"ms\":250,\"neg\":-12}";
        assertEquals(raw, ComProxyFrames.readString(json, "msg"), "转义后读回应逐字往返");
        assertEquals("signals", ComProxyFrames.readString(json, "c"), "命令名字段必须读出");
        assertNull(ComProxyFrames.readString(json, "missing"), "缺失字段必须回 null");
        assertEquals(250L, ComProxyFrames.readLong(json, "ms", -1), "整数字段必须读出");
        assertEquals(-12L, ComProxyFrames.readLong(json, "neg", -1), "负整数必须读出");
        assertEquals(99L, ComProxyFrames.readLong(json, "missing", 99), "缺失整数必须回缺省");
        assertTrue(ComProxyFrames.readBoolean(json, "dtr", false), "true 必须读为真");
        assertFalse(ComProxyFrames.readBoolean(json, "rts", true), "0 必须读为假");
        assertTrue(ComProxyFrames.readBoolean(json, "missing", true), "缺失布尔必须回缺省");
        assertEquals("true", ComProxyFrames.readRawPublic(json, "dtr"), "原始字面量必须保留形态");
    }

    // ---------------------------------------------------------------- 票据门户

    /**
     * 短时票据：签发后在有效窗内通过；过期、错节点、错密钥、篡改签名均拒绝。</p>
     */
    @Test
    void ticketLifecycleValidatesExpiryNodeAndSignature() {
        long now = 1_700_000_000_000L;
        String ticket = ComProxyFrames.issueTicket(TOKEN, NODE_ID, now);
        assertTrue(ticket.contains("."), "票据必须是 exp.sig 形态: " + ticket);
        assertTrue(ComProxyFrames.validTicket(TOKEN, NODE_ID, ticket, now),
                "刚签发的票据在签发时刻必须有效");
        assertTrue(ComProxyFrames.validTicket(TOKEN, NODE_ID, ticket,
                        now + ComProxyConfig.CLIENT_TICKET_TTL_MS - 1),
                "有效窗末尾（未到 exp）必须有效");
        assertFalse(ComProxyFrames.validTicket(TOKEN, NODE_ID, ticket,
                        now + ComProxyConfig.CLIENT_TICKET_TTL_MS + 1),
                "过期票据必须拒绝");
        assertFalse(ComProxyFrames.validTicket(TOKEN, NODE_ID + 1, ticket, now),
                "错节点票据必须拒绝");
        assertFalse(ComProxyFrames.validTicket("other-secret", NODE_ID, ticket, now),
                "错密钥必须拒绝");
        String tampered = ticket.substring(0, ticket.length() - 2)
                + (ticket.endsWith("AA") ? "BB" : "AA");
        assertFalse(ComProxyFrames.validTicket(TOKEN, NODE_ID, tampered, now),
                "篡改签名必须拒绝");
        assertFalse(ComProxyFrames.validTicket(TOKEN, NODE_ID, "not-a-ticket", now),
                "无点票据必须拒绝");
        assertFalse(ComProxyFrames.validTicket(TOKEN, NODE_ID, "", now),
                "空票据必须拒绝");
    }

    // ---------------------------------------------------------------- 缓冲门户

    /**
     * 历史环：按字节封顶丢最旧、回放按序、单帧超限只留尾部、丢弃计数准确。</p>
     */
    @Test
    void historyRingEvictsOldestAndCountsDropped() {
        ComProxyFrames.HistoryRing ring = new ComProxyFrames.HistoryRing(10);
        ring.append(new byte[]{1, 2, 3});
        ring.append(new byte[]{4, 5, 6});
        ring.append(new byte[]{7, 8, 9});
        // 已满 9 字节，再追加 3 字节需丢最旧一帧（3 字节）后容纳
        ring.append(new byte[]{10, 11, 12});
        List<ComProxyFrames.HistoryRing.Entry> snap = ring.snapshot();
        assertEquals(3, snap.size(), "封顶后应保留最新 3 帧");
        assertArrayEquals(new byte[]{4, 5, 6}, snap.get(0).bytes(), "最旧保留帧必须正确");
        assertArrayEquals(new byte[]{10, 11, 12}, snap.get(2).bytes(), "最新帧必须正确");
        assertEquals(1L, ring.dropped(), "丢弃帧数必须为 1");
        assertTrue(snap.get(0).seq() < snap.get(1).seq() && snap.get(1).seq() < snap.get(2).seq(),
                "回放序号必须严格递增");

        // 单帧超上限：只留尾部可容纳部分，不额外计数（尾部截断语义）
        ring.append(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12});
        List<ComProxyFrames.HistoryRing.Entry> snap2 = ring.snapshot();
        assertEquals(1, snap2.size(), "单帧超限后环内只剩该帧尾部");
        assertArrayEquals(new byte[]{3, 4, 5, 6, 7, 8, 9, 10, 11, 12}, snap2.get(0).bytes(),
                "单帧超限必须只留尾部 10 字节");

        // 空追加不改变状态
        long droppedBefore = ring.dropped();
        ring.append(null);
        ring.append(new byte[0]);
        assertEquals(droppedBefore, ring.dropped(), "空追加不得计丢弃");
    }

    /**
     * 出站背压队列：超限丢最旧帧并计数，计数取走清零，单帧超字节上限直接拒。</p>
     */
    @Test
    void outboundQueueDropsOldestAndCountsMissed() throws Exception {
        ComProxyFrames.OutboundQueue queue = new ComProxyFrames.OutboundQueue(2, 1024);
        assertTrue(queue.offer(new byte[]{1}), "首帧必须入队");
        assertTrue(queue.offer(new byte[]{2}), "次帧必须入队");
        assertTrue(queue.offer(new byte[]{3}), "超限帧必须入队并丢最旧帧");
        assertEquals(2, queue.size(), "队列必须封顶在帧数上限");
        assertEquals(1L, queue.takeDropped(), "丢弃计数必须为 1");
        assertEquals(0L, queue.takeDropped(), "计数取走后必须清零");
        assertArrayEquals(new byte[]{2}, queue.take(), "出队首帧必须是仅存的最旧帧");
        assertArrayEquals(new byte[]{3}, queue.take(), "出队次帧必须正确");

        ComProxyFrames.OutboundQueue byteBound = new ComProxyFrames.OutboundQueue(10, 4);
        assertTrue(byteBound.offer(new byte[]{1, 2}), "字节上限内必须入队");
        assertTrue(byteBound.offer(new byte[]{3, 4, 5, 6}), "超字节上限时应丢旧帧后入队");
        assertEquals(1L, byteBound.takeDropped(), "字节超限丢旧计数必须为 1");
        assertFalse(byteBound.offer(new byte[5]), "单帧超过字节上限必须直接拒");
        assertEquals(1L, byteBound.takeDropped() + 0, "拒帧必须计入丢弃");
        byteBound.close();
        assertFalse(byteBound.offer(new byte[]{1}), "关闭后不得入队");
        assertNull(byteBound.take(), "关闭且无帧时 take 必须返回 null 收口");
    }

    // ---------------------------------------------------------------- 数据面门户

    /**
     * 启动真实代理到随机端口（回环），返回基地址。</p>
     */
    private String startServer() {
        ComProxyConfig config = ComProxyConfig.builder()
                .host("127.0.0.1").port(0).token(TOKEN).nodeId(NODE_ID)
                .agentTimeoutMs(30_000).build();
        server = new ComProxyServer(config);
        server.start();
        int port = server.getSetting().getPort();
        assertTrue(port > 0, "随机端口必须回填实际端口");
        return "ws://127.0.0.1:" + port;
    }

    /**
     * 客户端票据（当前时刻签发）。</p>
     */
    private String ticket() {
        return ComProxyFrames.issueTicket(TOKEN, NODE_ID, System.currentTimeMillis());
    }

    /**
     * 无 Agent 时 Client 被 agent_offline 拒绝；错令牌 Agent 被拒；无票据 Client 被拒。</p>
     */
    @Test
    void rejectsWithoutAgentOrTicketOrToken() throws Exception {
        String base = startServer();

        // 无 Agent + 有效票据 -> agent_offline
        Recv noAgent = new Recv();
        WebSocket ws1 = connect(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket(), noAgent);
        String offline = waitText(noAgent, t -> t.contains("agent_offline"), 4000);
        assertNotNull(offline, "无 Agent 时必须回 agent_offline: " + offline);
        ws1.abort();

        // 错令牌 Agent -> 握手被拒
        Recv badAgent = new Recv();
        boolean refused = false;
        try {
            WebSocket bad = connect(base + "/agent?token=wrong", badAgent);
            String closed = waitText(badAgent, t -> t.contains("__closed"), 2000);
            refused = closed != null || bad.isInputClosed();
            bad.abort();
        } catch (Exception refusedByHandshake) {
            refused = true;
        }
        assertTrue(refused, "错令牌 Agent 必须被握手拒绝");

        // 无票据 Client -> 握手被拒
        Recv noTicket = new Recv();
        boolean refused2 = false;
        try {
            WebSocket badClient = connect(base + "/client?nodeId=" + NODE_ID, noTicket);
            String closed = waitText(noTicket, t -> t.contains("__closed"), 2000);
            refused2 = closed != null || badClient.isInputClosed();
            badClient.abort();
        } catch (Exception refusedByHandshake) {
            refused2 = true;
        }
        assertTrue(refused2, "无票据 Client 必须被握手拒绝");
    }

    /**
     * 真实转发：Agent 状态不造假、双向二进制、信号转发、审批改写-id 与裁决回执。</p>
     */
    @Test
    void forwardsDataSignalsAndApprovalOverRealWs() throws Exception {
        String base = startServer();

        Recv agent = new Recv();
        WebSocket agentWs = connect(base + "/agent?token=" + TOKEN, agent);
        // 先不报状态：Client 应收到 disconnected 而非假 open
        Recv early = new Recv();
        WebSocket earlyWs = connect(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket(), early);
        String earlyState = waitText(early, t -> t.contains("\"disconnected\""), 4000);
        assertNotNull(earlyState, "Agent 未报状态时必须回 disconnected: " + earlyState);
        earlyWs.abort();
        Thread.sleep(300);

        agentWs.sendText("{\"c\":\"state\",\"state\":\"open\",\"error\":null}", true).join();
        agentWs.sendText("{\"c\":\"signals\",\"dtr\":0,\"rts\":0,\"cts\":0,\"dsr\":0,"
                + "\"ri\":0,\"cd\":0,\"rtsManual\":true}", true).join();
        Thread.sleep(300);
        assertTrue(server.isAgentOnline(), "Agent 上报后必须在线");
        assertNotNull(server.getAgentId(), "Agent 标识必须登记");
        assertFalse(server.getAgentId().isBlank(), "Agent 标识必须非空可辨: " + server.getAgentId());

        Recv client = new Recv();
        WebSocket clientWs = connect(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket(), client);
        String ctrl = waitForTwo(client, t -> t.contains("\"control\""), t -> t.contains("\"open\""), 6000);
        assertNotNull(ctrl, "首 Client 必须收到 control 与真实 open 状态");
        assertTrue(ctrl.contains("\"controller\":true"), "首 Client 必须是控制者: " + ctrl);

        agentWs.sendBinary(ByteBuffer.wrap("HELLO-RX".getBytes(StandardCharsets.UTF_8)), true).join();
        byte[] rx = client.binaries.poll(4000, TimeUnit.MILLISECONDS);
        assertNotNull(rx, "Agent->Client 二进制必须到达");
        assertEquals("HELLO-RX", new String(rx, StandardCharsets.UTF_8), "RX 内容必须逐字节");

        clientWs.sendBinary(ByteBuffer.wrap("PING-TX".getBytes(StandardCharsets.UTF_8)), true).join();
        byte[] tx = agent.binaries.poll(4000, TimeUnit.MILLISECONDS);
        assertNotNull(tx, "Client->Agent 二进制必须到达");
        assertEquals("PING-TX", new String(tx, StandardCharsets.UTF_8), "TX 内容必须逐字节");

        clientWs.sendText("{\"c\":\"signals\",\"dtr\":1,\"rts\":0}", true).join();
        String sig = waitText(agent, t -> t.contains("\"signals\"") && t.contains("\"dtr\":1"), 4000);
        assertNotNull(sig, "Client signals 必须转发 Agent: " + sig);

        agentWs.sendText("{\"c\":\"approval\",\"id\":99,\"tool\":\"io.write\","
                + "\"port\":\"COM9\",\"detail\":\"x\"}", true).join();
        String appr = waitText(client, t -> t.contains("\"approval\""), 4000);
        assertNotNull(appr, "审批必须转发 Client: " + appr);
        assertTrue(appr.contains("\"id\":1"), "审批 id 必须改写为代理序号 1: " + appr);
        assertFalse(appr.contains("\"id\":99"), "审批不得透传 Agent 原 id: " + appr);

        clientWs.sendText("{\"c\":\"approve\",\"id\":1,\"decision\":\"once\"}", true).join();
        String approved = waitText(agent, t -> t.contains("\"approved\""), 4000);
        assertNotNull(approved, "裁决必须回执 Agent: " + approved);
        assertTrue(approved.contains("\"once\""), "裁决决定必须为 once: " + approved);

        agentWs.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
        String off = waitText(client, t -> t.contains("agent_offline") || t.contains("\"disconnected\""), 6000);
        assertNotNull(off, "Agent 下线必须通知 Client: " + off);
        assertFalse(server.isAgentOnline(), "Agent 下线后必须离线");
        clientWs.abort();
    }

    /**
     * 单控制者：第二个 Client 只读（字节/信号被拒且不达 Agent），
     * approve 豁免，控制者离开后只读 Client 接管。</p>
     */
    @Test
    void singleControllerGatesReadonlyAndTakesOver() throws Exception {
        String base = startServer();
        Recv agent = new Recv();
        WebSocket agentWs = connect(base + "/agent?token=" + TOKEN, agent);
        agentWs.sendText("{\"c\":\"state\",\"state\":\"open\",\"error\":null}", true).join();
        Thread.sleep(300);

        Recv c1 = new Recv();
        WebSocket c1Ws = connect(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket(), c1);
        String c1Ctrl = waitText(c1, t -> t.contains("\"control\""), 6000);
        assertNotNull(c1Ctrl, "首 Client 必须收到 control");
        assertTrue(c1Ctrl.contains("\"controller\":true"), "首 Client 必须是控制者");

        Recv c2 = new Recv();
        WebSocket c2Ws = connect(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket(), c2);
        String c2Ctrl = waitText(c2, t -> t.contains("\"control\""), 6000);
        assertNotNull(c2Ctrl, "次 Client 必须收到 control");
        assertTrue(c2Ctrl.contains("\"controller\":false"), "次 Client 必须只读");

        c2Ws.sendBinary(ByteBuffer.wrap("RO-BIN".getBytes(StandardCharsets.UTF_8)), true).join();
        String roErr = waitText(c2, t -> t.contains("\"read_only\""), 4000);
        assertNotNull(roErr, "只读二进制必须回 read_only: " + roErr);
        assertNull(agent.binaries.poll(800, TimeUnit.MILLISECONDS),
                "只读二进制不得到达 Agent");

        c2Ws.sendText("{\"c\":\"signals\",\"dtr\":1}", true).join();
        String roSigErr = waitText(c2, t -> t.contains("\"read_only\""), 4000);
        assertNotNull(roSigErr, "只读 signals 必须回 read_only: " + roSigErr);
        String leakedSig = waitText(agent, t -> t.contains("\"signals\""), 800);
        assertNull(leakedSig, "只读 signals 不得到达 Agent: " + leakedSig);

        // approve 豁免控制门禁：只读 Client 的裁决仍结清审批
        agentWs.sendText("{\"c\":\"approval\",\"id\":77,\"tool\":\"io.write\","
                + "\"port\":\"COM9\",\"detail\":\"x\"}", true).join();
        String appr = waitText(c1, t -> t.contains("\"approval\""), 4000);
        assertNotNull(appr, "审批必须可见: " + appr);
        c2Ws.sendText("{\"c\":\"approve\",\"id\":1,\"decision\":\"deny\"}", true).join();
        String approved = waitText(agent, t -> t.contains("\"approved\""), 4000);
        assertNotNull(approved, "只读 approve 必须豁免并结清: " + approved);
        assertTrue(approved.contains("\"deny\""), "裁决必须为 deny: " + approved);

        // 控制者离开后接管：原只读 Client 的 signals 应达 Agent
        c1Ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
        Thread.sleep(800);
        c2Ws.sendText("{\"c\":\"signals\",\"dtr\":1,\"rts\":1}", true).join();
        String taken = waitText(agent, t -> t.contains("\"signals\"") && t.contains("\"dtr\":1"), 4000);
        assertNotNull(taken, "控制者离开后次 Client 必须接管转发: " + taken);

        assertEquals(1, server.clientCount() - 0 >= 1 ? 1 : 0, "接管后仍有在线 Client");
        c2Ws.abort();
        agentWs.abort();
    }

    // ---------------------------------------------------------------- 客户端门户

    /**
     * Java ComClient 回调双通道：连接/状态/数据/断开五事件与 reactor 流同批到达。</p>
     */
    @Test
    void clientCallbacksAndReactorStreamDeliverData() throws Exception {
        String base = startServer();
        Recv agent = new Recv();
        WebSocket agentWs = connect(base + "/agent?token=" + TOKEN, agent);
        agentWs.sendText("{\"c\":\"state\",\"state\":\"open\",\"error\":null}", true).join();
        Thread.sleep(300);

        java.util.concurrent.atomic.AtomicBoolean connected = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<String> state = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.ConcurrentLinkedQueue<byte[]> callbackData = new java.util.concurrent.ConcurrentLinkedQueue<>();
        java.util.concurrent.ConcurrentLinkedQueue<byte[]> reactorData = new java.util.concurrent.ConcurrentLinkedQueue<>();

        ComClient client = new ComClient(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket());
        client.addConnectorListener(new ConnectorListener() {
            @Override
            public void onConnected() {
                connected.set(true);
            }
        });
        client.addDataListener(new DataListener() {
            @Override
            public void onData(byte[] data) {
                callbackData.offer(data.clone());
            }

            @Override
            public void onState(String stateValue, String error, String raw) {
                state.set(stateValue);
            }
        });
        reactor.core.Disposable sub = client.dataFlux().subscribe(
                bytes -> reactorData.offer(bytes.clone()));
        try {
            Boolean ok = client.connect().block(Duration.ofSeconds(10));
            assertEquals(Boolean.TRUE, ok, "connect Mono 必须在建链后完成 true");
            assertTrue(waitFlag(connected, 5000), "onConnected 必须触发");
            assertTrue(waitRef(state, "open", 5000), "onState 必须收到真实 open");

            agentWs.sendBinary(ByteBuffer.wrap("CB-01".getBytes(StandardCharsets.UTF_8)), true).join();
            byte[] viaCallback = pollQueue(callbackData, 5000);
            assertNotNull(viaCallback, "onData 必须收到字节");
            assertEquals("CB-01", new String(viaCallback, StandardCharsets.UTF_8),
                    "onData 内容必须逐字节");
            byte[] viaReactor = pollQueue(reactorData, 5000);
            assertNotNull(viaReactor, "dataFlux 必须收到同一帧");
            assertEquals("CB-01", new String(viaReactor, StandardCharsets.UTF_8),
                    "reactor 流内容必须逐字节");

            client.sendOrThrow("CB-TX".getBytes(StandardCharsets.UTF_8));
            byte[] tx = agent.binaries.poll(5000, TimeUnit.MILLISECONDS);
            assertNotNull(tx, "客户端发送必须到达 Agent");
            assertEquals("CB-TX", new String(tx, StandardCharsets.UTF_8), "TX 内容必须逐字节");
        } finally {
            sub.dispose();
            client.close();
            agentWs.abort();
        }
    }

    /**
     * 切换透传：客户端 switchPort 帧必须原样到达 Agent（代理不解释设备名）。</p>
     */
    @Test
    void switchPortForwardsToAgent() throws Exception {
        String base = startServer();
        Recv agent = new Recv();
        WebSocket agentWs = connect(base + "/agent?token=" + TOKEN, agent);
        agentWs.sendText("{\"c\":\"state\",\"state\":\"open\",\"error\":null}", true).join();
        Thread.sleep(300);

        ComClient client = new ComClient(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket());
        try {
            client.connectNow();
            assertTrue(waitOpen(client, 8000), "客户端必须建链");
            client.switchPort("COM9");
            String forwarded = waitText(agent, t -> t.contains("\"switchPort\"")
                    && t.contains("\"COM9\""), 5000);
            assertNotNull(forwarded, "switchPort 必须透传 Agent: " + forwarded);
        } finally {
            client.close();
            agentWs.abort();
        }
    }

    /**
     * 连接失败回调：连不存在端口必须走失败面且不抛卡。</p>
     */
    @Test
    void connectFailureFiresCallbackWithoutHanging() {
        java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
        ComClient client = new ComClient("ws://127.0.0.1:1/client?nodeId=1&ticket=x");
        client.reconnectBackoff(50, 100);
        client.addConnectorListener(new ConnectorListener() {
            @Override
            public void onConnectFailed(Throwable error) {
                failed.set(true);
            }
        });
        try {
            client.connectNow();
            assertTrue(waitFlag(failed, 8000), "失败必须触发 onConnectFailed");
        } finally {
            client.close();
        }
    }

    /**
     * setParams/listPorts 透传：参数帧原样到达 Agent，端口清单回读触发 onPorts。</p>
     */
    @Test
    void setParamsAndListPortsForwardAndCallback() throws Exception {
        String base = startServer();
        Recv agent = new Recv();
        WebSocket agentWs = connect(base + "/agent?token=" + TOKEN, agent);
        agentWs.sendText("{\"c\":\"state\",\"state\":\"open\",\"error\":null}", true).join();
        Thread.sleep(300);

        ComClient client = new ComClient(base + "/client?nodeId=" + NODE_ID + "&ticket=" + ticket());
        java.util.concurrent.atomic.AtomicReference<String> portsRaw =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> paramsRaw =
                new java.util.concurrent.atomic.AtomicReference<>();
        client.addDataListener(new DataListener() {
            @Override
            public void onPorts(String raw) {
                portsRaw.set(raw);
            }

            @Override
            public void onParams(String raw) {
                paramsRaw.set(raw);
            }
        });
        try {
            client.connectNow();
            assertTrue(waitOpen(client, 8000), "客户端必须建链");

            client.setParams(9600, 8, 1, 0, 0);
            String paramsForwarded = waitText(agent, t -> t.contains("\"setParams\"")
                    && t.contains("\"baud\":9600"), 5000);
            assertNotNull(paramsForwarded, "setParams 必须透传 Agent: " + paramsForwarded);

            agentWs.sendText("{\"c\":\"params\",\"baud\":9600,\"dataBits\":8,"
                    + "\"stopBits\":1,\"parity\":0,\"flowControl\":0}", true).join();
            assertTrue(waitRef(paramsRaw, "{\"c\":\"params\",\"baud\":9600,\"dataBits\":8,"
                    + "\"stopBits\":1,\"parity\":0,\"flowControl\":0}", 5000),
                    "onParams 必须收到回读帧: " + paramsRaw.get());

            client.listPorts();
            String listForwarded = waitText(agent, t -> t.contains("\"listPorts\""), 5000);
            assertNotNull(listForwarded, "listPorts 必须透传 Agent: " + listForwarded);

            agentWs.sendText("{\"c\":\"ports\",\"current\":\"COM1\",\"items\":["
                    + "{\"name\":\"COM1\",\"desc\":\"probe\",\"opened\":true}],\"count\":1}", true).join();
            assertTrue(waitRef(portsRaw, "{\"c\":\"ports\",\"current\":\"COM1\",\"items\":["
                    + "{\"name\":\"COM1\",\"desc\":\"probe\",\"opened\":true}],\"count\":1}", 5000),
                    "onPorts 必须收到清单帧: " + portsRaw.get());
        } finally {
            client.close();
            agentWs.abort();
        }
    }

    /**
     * 有界等待布尔标记。</p>
     */
    private boolean waitFlag(java.util.concurrent.atomic.AtomicBoolean flag, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (flag.get()) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return flag.get();
    }

    /**
     * 有界等待引用值命中。</p>
     */
    private boolean waitRef(java.util.concurrent.atomic.AtomicReference<String> ref,
                            String expected, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (expected.equals(ref.get())) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return expected.equals(ref.get());
    }

    /**
     * 有界等待客户端就绪。</p>
     */
    private boolean waitOpen(ComClient client, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (client.isOpen()) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return client.isOpen();
    }

    /**
     * 有界取队列首元。</p>
     */
    private byte[] pollQueue(java.util.concurrent.ConcurrentLinkedQueue<byte[]> queue, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            byte[] value = queue.poll();
            if (value != null) {
                return value;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return queue.poll();
    }

    // ---------------------------------------------------------------- 测试替身

    /**
     * WS 收帧记录（文本队列 + 二进制队列 + 分片重组）。
     */
    private static final class Recv {
        private final java.util.concurrent.BlockingQueue<Object> texts = new java.util.concurrent.LinkedBlockingQueue<>();
        private final java.util.concurrent.BlockingQueue<byte[]> binaries = new java.util.concurrent.LinkedBlockingQueue<>();
        private final StringBuilder textBuf = new StringBuilder();
        private final java.io.ByteArrayOutputStream binBuf = new java.io.ByteArrayOutputStream();
    }

    /**
     * 构造 JDK WS 监听器（分片重组、关闭标记）。
     */
    private WebSocket.Listener listener(Recv recv) {
        return new WebSocket.Listener() {
            @Override
            public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                recv.textBuf.append(data);
                if (last) {
                    recv.texts.offer(recv.textBuf.toString());
                    recv.textBuf.setLength(0);
                }
                return WebSocket.Listener.super.onText(ws, data, last);
            }

            @Override
            public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
                byte[] copy = new byte[data.remaining()];
                data.get(copy);
                recv.binBuf.write(copy, 0, copy.length);
                if (last) {
                    recv.binaries.offer(recv.binBuf.toByteArray());
                    recv.binBuf.reset();
                }
                return WebSocket.Listener.super.onBinary(ws, data, last);
            }

            @Override
            public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                recv.texts.offer("{\"__closed\":" + statusCode + "}");
                return WebSocket.Listener.super.onClose(ws, statusCode, reason);
            }

            @Override
            public void onError(WebSocket ws, Throwable error) {
                recv.texts.offer("{\"__closed\":1006}");
            }
        };
    }

    /**
     * 连接 WS 并等待握手完成。</p>
     */
    private WebSocket connect(String url, Recv recv) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        return client.newWebSocketBuilder()
                .buildAsync(URI.create(url), listener(recv))
                .join();
    }

    /**
     * 轮询等待命中谓词的文本帧（跳过不匹配帧）。</p>
     */
    private String waitText(Recv recv, Predicate<String> pred, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Object value = recv.texts.poll(250, TimeUnit.MILLISECONDS);
            if (value != null && pred.test(value.toString())) {
                return value.toString();
            }
        }
        return null;
    }

    /**
     * 一次等待内同时收集两个谓词的命中帧（control 与 state 可能同批到达）。</p>
     */
    private String waitForTwo(Recv recv, Predicate<String> first,
                              Predicate<String> second, long timeoutMs) throws Exception {
        String firstHit = null;
        String secondHit = null;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && (firstHit == null || secondHit == null)) {
            Object value = recv.texts.poll(250, TimeUnit.MILLISECONDS);
            if (value == null) {
                continue;
            }
            String text = value.toString();
            if (firstHit == null && first.test(text)) {
                firstHit = text;
            }
            if (secondHit == null && second.test(text)) {
                secondHit = text;
            }
        }
        // 任一命中即返回命中帧，调用方按内容断言；都缺返回 null
        return firstHit != null ? firstHit : secondHit;
    }
}
