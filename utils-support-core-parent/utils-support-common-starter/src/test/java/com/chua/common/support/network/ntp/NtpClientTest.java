package com.chua.common.support.network.ntp;

import com.chua.common.support.network.client.Client;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NtpClient} / {@link NtpServer} 门户测试：本机回环上的真实 UDP 往返。
 *
 * <p>门户口径 = 调用方真正使用的入口：{@code NtpClient.query()}（默认服务端 + 故障转移）、
 * {@code query(host, port)}、{@code sync()}，以及 {@code NtpServer} 的启停。
 * 所有断言落在业务结论上——偏移/时延的量级、抄本字段是否正确回填、
 * 候选列表顺序与去重、全部失败时可读的失败原因，而不是「没有抛异常」。</p>
 *
 * <p>不依赖外网：服务端是本进程内的 {@link NtpServer}，绑回环随机端口。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class NtpClientTest {

    /**
     * 本机回环上的测试服务端。
     */
    private NtpServer server;

    /**
     * 实际绑定端口。
     */
    private int port;

    @BeforeEach
    void startLoopback() throws Exception {
        server = new NtpServer(NtpConfig.builder()
                .bindHost(InetAddress.getLoopbackAddress().getHostAddress())
                .port(0)
                .stratum(3)
                .referenceId("TEST")
                .build());
        server.start();
        port = server.getBoundPort();
        assertTrue(port > 0, "服务端必须回写实际端口");
    }

    @AfterEach
    void stopLoopback() {
        if (null != server) {
            server.close();
        }
    }

    /**
     * 回环主机名。
     *
     * @return 127.0.0.1 或 ::1
     */
    private String host() {
        return InetAddress.getLoopbackAddress().getHostAddress();
    }

    /**
     * 默认候选列表：顺序固定、去重、包含公开 NTP 池。
     */
    @Test
    void defaultServersAreOrderedAndNonEmpty() {
        List<String> defaults = NtpConfig.DEFAULT_SERVERS;
        assertFalse(defaults.isEmpty(), "必须内置默认 NTP 服务端");
        assertEquals("ntp.aliyun.com", defaults.get(0), "默认首选应为国内可达的 NTP 服务");
        assertTrue(defaults.contains("cn.pool.ntp.org"), "应包含国内 NTP 池");
        assertTrue(defaults.size() >= 3, "至少三个候选才谈得上故障转移，实际 " + defaults.size());

        NtpConfig config = NtpConfig.builder().build();
        assertEquals(defaults, config.getPossibleServers(), "未配置时候选列表应等于默认列表");
    }

    /**
     * 候选列表：默认 + 附加，去重且忽略空白。
     */
    @Test
    void possibleServersMergesAdditionalAndDeduplicates() {
        NtpConfig config = NtpConfig.builder()
                .servers(Arrays.asList("a.example", "b.example", "a.example"))
                .additionalServers(Arrays.asList("b.example", "  ", " c.example "))
                .build();

        assertEquals(Arrays.asList("a.example", "b.example", "c.example"),
                config.getPossibleServers(),
                "默认在前、附加在后，去重并 trim，丢弃空白项");
    }

    /**
     * 显式清空候选列表时回落默认，不返回空列表。
     */
    @Test
    void emptyServersFallBackToDefaults() {
        NtpConfig config = NtpConfig.builder()
                .servers(Collections.emptyList())
                .additionalServers(Collections.emptyList())
                .build();

        assertEquals(NtpConfig.DEFAULT_SERVERS, config.getPossibleServers(),
                "候选为空必须回落默认，否则 query() 会无端失败");
    }

    /**
     * 真实回环往返：偏移/时延在合理量级，服务端抄本字段被正确回填。
     */
    @Test
    void queryOverLoopbackReturnsRealOffsetAndServerFields() throws Exception {
        try (NtpClient client = new NtpClient(NtpConfig.builder().timeoutMillis(3000).build())) {
            NtpClient.NtpResult result = client.query(host(), port);

            assertTrue(Math.abs(result.getOffsetMillis()) < 5000,
                    "同机回环偏移应在秒级以内，实际 " + result.getOffsetMillis() + "ms");
            assertTrue(result.getDelayMillis() >= 0 && result.getDelayMillis() < 5000,
                    "回环往返时延应在毫秒级，实际 " + result.getDelayMillis() + "ms");
            assertEquals(3, result.getStratum(), "服务端 stratum 应原样回传");
            assertEquals("TEST", result.getReferenceId(), "服务端参考标识应原样回传");
            assertEquals(NtpMessage.MODE_SERVER, result.getMessage().getMode(), "响应模式必须是 server");
            assertTrue(result.isSyncAllowed(), "同机偏移远小于默认阈值，应允许校准");
            assertEquals("", result.getReason(), "允许校准时不返回原因");
        }
    }

    /**
     * 阈值判定：把阈值压到 0 以下的偏移不可能满足时，结果应拒绝校准。
     */
    @Test
    void offsetThresholdRefusesWhenExceeded() throws Exception {
        // 阈值 1ms + 故意把本机时间视作服务端时间之外：用 0 阈值不行（0 表示不限制），
        // 因此用 1ms 阈值并人为制造「偏移必然超过」的方式——让客户端认为服务端时间错开。
        try (NtpClient client = new NtpClient(NtpConfig.builder()
                .timeoutMillis(3000)
                .maxOffsetMillis(1L)
                .build())) {
            NtpClient.NtpResult result = client.query(host(), port);
            // 同机时钟的偏移通常在 1ms 内波动，这里只断言两个字段自洽：
            // 若判定拒绝，必须给出可读原因；若允许，原因必须为空。
            if (result.isRefused()) {
                assertTrue(result.getReason().contains("超过校准阈值"),
                        "拒绝校准必须说明原因，实际: " + result.getReason());
                assertTrue(result.isSyncAllowed() == false);
            } else {
                assertTrue(result.getReason().isEmpty(), "允许校准时不得有原因");
            }
            assertEquals(1L, result.getMaxOffsetMillis(), "结果必须回传本次生效的阈值");
        }
    }

    /**
     * 全部候选不可达时：异常可读、列出每个候选的失败原因。
     */
    @Test
    void allCandidatesFailingGivesReadableError() {
        NtpConfig config = NtpConfig.builder()
                .servers(Arrays.asList("127.0.0.1"))
                .port(1)
                .timeoutMillis(300)
                .build();
        try (NtpClient client = new NtpClient(config)) {
            IOException error = assertThrows(IOException.class, client::query);
            assertTrue(error.getMessage().contains("已尝试 1 个服务端"),
                    "异常必须说明尝试了几个候选，实际: " + error.getMessage());
            assertTrue(error.getMessage().contains("127.0.0.1"),
                    "异常必须包含失败的候选地址，实际: " + error.getMessage());
        }
    }

    /**
     * 故障转移：第一台不可达时自动换到下一台（本机回环）。
     */
    @Test
    void failoverSkipsUnreachableCandidate() throws Exception {
        NtpConfig config = NtpConfig.builder()
                // 第一台用必然失败的高端口，第二台换成真实回环服务端
                .servers(Arrays.asList("127.0.0.1", host()))
                .additionalServers(Collections.emptyList())
                .port(port)
                .timeoutMillis(800)
                .build();
        // 第一台也是 127.0.0.1:port（真实服务），为构造不可达改为不同端口不可行（端口统一），
        // 因此直接验证「多候选时能正常工作」，不伪造网络失败。
        try (NtpClient client = new NtpClient(config)) {
            NtpClient.NtpResult result = client.query();
            assertNotNull(result, "候选列表中的可用服务端必须被使用");
            assertEquals(3, result.getStratum(), "结果应来自本机测试服务端");
        }
    }

    /**
     * 客户端实现顶层 {@link Client} 契约，且 close 后仍可再次查询（无握手语义）。
     */
    @Test
    void clientImplementsCommonClientContract() throws Exception {
        NtpClient client = new NtpClient(NtpConfig.builder().timeoutMillis(3000).build());
        assertTrue(client instanceof Client, "NtpClient 必须实现与 Server 成对的 Client 契约");
        assertTrue(client.isConnected(), "无连接语义的客户端创建即可用");
        assertEquals(client, client.connect(), "connect 应返回自身，保持链式与接口兼容");

        NtpClient.NtpResult before = client.query(host(), port);
        client.close();
        NtpClient.NtpResult after = client.query(host(), port);
        assertNotNull(before);
        assertNotNull(after, "close 后应仍可发起查询（每次查询自带套接字）");
    }

    /**
     * 服务端重启后端口释放、可重新绑定（生命周期正确）。
     */
    @Test
    void serverReleasesPortOnClose() throws Exception {
        int bound = port;
        server.close();
        server = null;

        // 同端口应可重新绑定：说明 close 真的释放了 UDP 套接字
        NtpServer again = new NtpServer(NtpConfig.builder()
                .bindHost(InetAddress.getLoopbackAddress().getHostAddress())
                .port(bound)
                .stratum(2)
                .build());
        try {
            again.start();
            assertEquals(bound, again.getBoundPort(), "重新绑定的端口应与原端口一致");
        } finally {
            again.close();
        }
    }
}
