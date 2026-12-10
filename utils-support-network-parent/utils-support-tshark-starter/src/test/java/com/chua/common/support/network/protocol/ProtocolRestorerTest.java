package com.chua.common.support.network.protocol;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProtocolRestorer} 门户测试：覆盖 SPI 注册的全部 34 个协议还原器。
 *
 * <p>门户口径：调用方只经 {@link ServiceProvider} 列举并按
 * {@code canRestore / restore / getProtocolName / getPriority} 使用，
 * 因此断言全部落在门户入口，不为各协议实现类建测试。</p>
 *
 * <p>契约分三层：</p>
 * <ul>
 *   <li><b>注册表</b>——每个实现都有非空协议名、唯一、优先级合法；</li>
 *   <li><b>健壮性</b>——pcap 收到的是任意字节，任何还原器对异种数据都不得抛异常；</li>
 *   <li><b>可读性</b>——命中后必须产出真实协议文本（请求行、banner、命令），不能返回空串。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ProtocolRestorerTest {

    /**
     * 协议上下文为空时的调用形态（还原器必须容忍缺上下文）。
     */
    private static final Map<String, Object> EMPTY = new LinkedHashMap<>();

    /**
     * 覆盖文本、二进制、空、截断的异种负载。
     *
     * @return 负载列表
     */
    private static List<byte[]> payloads() {
        List<byte[]> list = new ArrayList<>();
        list.add(new byte[0]);
        list.add(new byte[]{0x00});
        list.add(new byte[]{0x7f, 0x01, 0x02, (byte) 0xff});
        list.add("GET /index.html HTTP/1.1\r\nHost: a.com\r\n\r\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        list.add("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi"
                .getBytes(StandardCharsets.ISO_8859_1));
        list.add("SSH-2.0-OpenSSH_8.9\r\n".getBytes(StandardCharsets.ISO_8859_1));
        list.add("USER anonymous\r\nPASS x\r\n".getBytes(StandardCharsets.ISO_8859_1));
        list.add("PING\r\n".getBytes(StandardCharsets.ISO_8859_1));
        list.add(new byte[]{0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        list.add(new byte[]{0x10, 0x0c, 0x00, 0x04, 0x4d, 0x51, 0x54, 0x54, 0x04, 0x02, 0x00, 0x3c, 0x00, 0x00});
        list.add(new byte[64]);
        return list;
    }

    /**
     * 注册表完整性：实现全部可实例化、协议名唯一非空、优先级合法且稳定。
     */
    @Test
    void registryExposesAllRestorersWithStableMetadata() {
        Map<String, ProtocolRestorer> all = ServiceProvider.of(ProtocolRestorer.class).list();

        assertTrue(all.size() >= 30, "至少应注册 30 个协议还原器，实际 " + all.size());
        assertFalse(all.containsValue(null), "list() 不得包含 null 实例");

        Set<String> protocolNames = new HashSet<>();
        for (Map.Entry<String, ProtocolRestorer> entry : all.entrySet()) {
            ProtocolRestorer restorer = entry.getValue();
            assertNotNull(restorer, "实现不得为 null: " + entry.getKey());
            String name = restorer.getProtocolName();
            assertNotNull(name, "协议名不得为 null: " + entry.getKey());
            assertFalse(name.isBlank(), "协议名不得为空白: " + entry.getKey());
            assertTrue(protocolNames.add(name), "协议名必须唯一，重复: " + name);

            int priority = restorer.getPriority();
            assertTrue(priority >= 0, "优先级不得为负: " + name + " -> " + priority);
            assertTrue(priority <= 1000, "优先级应是有界值: " + name + " -> " + priority);
            assertEquals(priority, restorer.getPriority(), "优先级必须稳定: " + name);
        }

        Set<String> expected = Set.of("http", "https", "http2", "dns", "ftp", "ssh", "telnet", "icmp",
                "dhcp", "ntp", "arp", "smtp", "rtp", "smb", "mqtt", "amqp", "mysql", "postgresql",
                "redis", "mongodb", "kafka", "rtsp", "sip", "websocket", "modbus", "coap", "rdp", "smpp", "msrp");
        assertTrue(protocolNames.containsAll(expected),
                "核心协议必须都已注册，缺失: " + difference(expected, protocolNames));
    }

    /**
     * 健壮性：对任何异种负载，{@code canRestore} 与 {@code restore} 都不得抛异常。
     *
     * <p>pcap 还原是在任意报文上跑的，一个还原器抛异常会中断整条链路，
     * 因此「不抛异常」是与「能还原」并列的硬契约。</p>
     */
    @Test
    void restorersNeverThrowOnForeignPayloads() {
        Map<String, ProtocolRestorer> all = ServiceProvider.of(ProtocolRestorer.class).list();
        List<String> problems = new ArrayList<>();

        for (Map.Entry<String, ProtocolRestorer> entry : all.entrySet()) {
            for (byte[] payload : payloads()) {
                try {
                    boolean match = entry.getValue().canRestore(EMPTY, payload);
                    if (match) {
                        String text = entry.getValue().restore(EMPTY, payload);
                        if (text == null || text.isEmpty()) {
                            problems.add(entry.getKey() + " 命中后返回空文本");
                        }
                    }
                } catch (Throwable t) {
                    problems.add(entry.getKey() + " 抛 " + t.getClass().getSimpleName()
                            + ": " + t.getMessage());
                }
            }
        }
        assertTrue(problems.isEmpty(), "还原器不得对异种负载抛异常或返回空文本: " + problems);
    }

    /**
     * HTTP 还原：默认还原器识别请求并输出可读请求行与请求头。
     */
    @Test
    void httpRestorerRendersRequestAndResponse() {
        ProtocolRestorer http = ServiceProvider.of(ProtocolRestorer.class).getExtension("default");
        assertNotNull(http, "默认还原器必须存在");
        assertEquals("http", http.getProtocolName());

        byte[] request = "GET /index.html HTTP/1.1\r\nHost: a.com\r\n\r\n"
                .getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(http.canRestore(EMPTY, request), "必须识别 HTTP 请求");
        String text = http.restore(EMPTY, request);
        assertTrue(text.contains("GET /index.html"), "必须保留请求行: " + text);
        assertTrue(text.contains("Host: a.com"), "必须保留请求头: " + text);

        byte[] response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi"
                .getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(http.canRestore(EMPTY, response), "必须识别 HTTP 响应");
        String respText = http.restore(EMPTY, response);
        assertTrue(respText.contains("200 OK"), "必须保留状态行: " + respText);

        assertFalse(http.canRestore(EMPTY, new byte[]{0x7f, 0x01, 0x02}), "二进制不得被当成 HTTP");
    }

    /**
     * SSH / FTP / MQTT 的真实载荷：命中的还原器必须给出协议文本。
     */
    @Test
    void textProtocolsRenderTheirBannersAndCommands() {
        ServiceProvider<ProtocolRestorer> provider = ServiceProvider.of(ProtocolRestorer.class);

        byte[] banner = "SSH-2.0-OpenSSH_8.9\r\n".getBytes(StandardCharsets.ISO_8859_1);
        ProtocolRestorer ssh = provider.getExtension("ssh");
        assertNotNull(ssh);
        assertTrue(ssh.canRestore(EMPTY, banner), "必须识别 SSH banner");
        assertTrue(ssh.restore(EMPTY, banner).contains("SSH-2.0"), "必须保留 banner 原文");

        byte[] ftp = "USER anonymous\r\nPASS x\r\n".getBytes(StandardCharsets.ISO_8859_1);
        ProtocolRestorer ftpRestorer = provider.getExtension("ftp");
        assertNotNull(ftpRestorer);
        assertTrue(ftpRestorer.canRestore(EMPTY, ftp), "必须识别 FTP 命令");
        assertTrue(ftpRestorer.restore(EMPTY, ftp).contains("USER"), "必须保留 FTP 命令原文");

        byte[] mqtt = new byte[]{0x10, 0x0c, 0x00, 0x04, 0x4d, 0x51, 0x54, 0x54, 0x04, 0x02, 0x00, 0x3c, 0x00, 0x00};
        ProtocolRestorer mqttRestorer = provider.getExtension("mqtt");
        assertNotNull(mqttRestorer);
        assertTrue(mqttRestorer.canRestore(EMPTY, mqtt), "必须识别 MQTT CONNECT");
        assertFalse(mqttRestorer.restore(EMPTY, mqtt).isEmpty(), "MQTT 还原结果不得为空");
    }

    /**
     * 协议名与 SPI 键自洽：按键取到的实例，其 {@code getProtocolName()} 非空，
     * 且按名再次取回是同一个实现类型。
     */
    @Test
    void extensionKeysResolveToConsistentImplementations() {
        ServiceProvider<ProtocolRestorer> provider = ServiceProvider.of(ProtocolRestorer.class);
        Set<String> keys = provider.getExtensions();
        assertFalse(keys.isEmpty(), "注册表不得为空");

        for (String key : keys) {
            ProtocolRestorer restorer = provider.getExtension(key);
            assertNotNull(restorer, "按键必须能取到实现: " + key);
            assertNotNull(restorer.getProtocolName(), "协议名不得为 null: " + key);
            ProtocolRestorer again = provider.getExtension(key.toLowerCase());
            assertNotNull(again, "大小写不敏感应命中: " + key);
            assertEquals(restorer.getClass(), again.getClass(),
                    "同一键必须解析到同一实现类型: " + key);
        }
    }

    /**
     * 计算差集，用于失败信息。
     *
     * @param expected 期望集合
     * @param actual   实际集合
     * @return 缺失项
     */
    private static Set<String> difference(Set<String> expected, Set<String> actual) {
        Set<String> missing = new HashSet<>(expected);
        missing.removeAll(actual);
        return missing;
    }
}
