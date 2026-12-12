package com.chua.common.support.network.dns;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DnsServerProvider} 门户测试：simple 实现的内存 zone 与 UDP 应答。
 *
 * <p>门户入口 = {@link DnsServerProvider#create(String)}；
 * 查询走本机 UDP 回环真实发包（自组 DNS 报文），不依赖外网与系统解析。
 * 断言落在「注册表、未启动端口为 -1、同名同型同内容幂等、启动后 port(0) 分配真实端口、
 * A 查询应答 ANCOUNT=1 且回显事务 ID、按名+型删除、stop 后端口回 -1」上。</p>
 */
class DnsServerProviderTest {

    private static byte[] buildQuery(String name, int qtype) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00}, 0, 12);
        for (String label : name.split("\\.")) {
            out.write(label.length());
            out.write(label.getBytes(StandardCharsets.UTF_8), 0, label.length());
        }
        out.write(0);
        out.write(new byte[]{(byte) (qtype >> 8), (byte) qtype, 0x00, 0x01}, 0, 4);
        return out.toByteArray();
    }

    @Test
    void simpleServerIsRegistered() {
        Set<String> names = ServiceProvider.of(DnsServerProvider.class).getExtensions();
        assertTrue(names.contains("SIMPLE"), "注册表必须含 SIMPLE，实际 " + names);
        DnsServerProvider server = DnsServerProvider.create(DnsServerProvider.SIMPLE);
        assertNotNull(server);
        assertEquals(SimpleDnsServer.class, server.getClass());
        assertNull(DnsServerProvider.create("no-such-server"), "未知实现必须返回 null");
        assertEquals(-1, server.getPort(), "未启动前端口必须为 -1");
    }

    @Test
    void recordsAreIdempotentAndRemovable() {
        DnsServerProvider server = DnsServerProvider.create(DnsServerProvider.SIMPLE);
        DnsRecord a = DnsRecord.builder().name("app.test.local").type("A").content("127.0.0.1").ttl(30).build();
        assertEquals(server, server.addRecord(a), "addRecord 必须返回自身可链式");
        server.addRecord(a);
        assertEquals(1, server.listRecords().size(),
                "同名同型同内容重复添加必须幂等（RRset 语义），实际 " + server.listRecords());
        server.addRecord(DnsRecord.builder().name("app.test.local").type("TXT").content("hello").build());
        assertEquals(2, server.listRecords().size(), "同名不同型应共存");
        server.removeRecord("app.test.local", "A");
        assertEquals(1, server.listRecords().size(), "移除 A 后只剩 TXT");
        assertEquals("TXT", server.listRecords().get(0).getType());
    }

    @Test
    void udpQueryIsAnsweredFromMemoryZone() throws Exception {
        DnsServerProvider server = DnsServerProvider.create(DnsServerProvider.SIMPLE)
                .config(DnsConfig.builder().zoneName("test.local").build())
                .port(0);
        server.addRecord(DnsRecord.builder().name("app.test.local").type("A").content("127.0.0.1").ttl(30).build());
        server.start();
        try {
            int port = server.getPort();
            assertTrue(port > 0, "port(0) 启动后必须分配真实端口，实际 " + port);
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setSoTimeout(3000);
                byte[] query = buildQuery("app.test.local", 1);
                socket.send(new DatagramPacket(query, query.length, InetAddress.getLoopbackAddress(), port));
                byte[] buffer = new byte[512];
                DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                socket.receive(response);
                byte[] data = response.getData();
                assertEquals(0x12, data[0] & 0xff, "应答必须回显事务 ID 高字节");
                assertEquals(0x34, data[1] & 0xff, "应答必须回显事务 ID 低字节");
                int anCount = ((data[6] & 0xff) << 8) | (data[7] & 0xff);
                assertEquals(1, anCount, "A 查询必须恰好应答 1 条记录");
            }
        } finally {
            server.stop();
        }
        assertEquals(-1, server.getPort(), "stop 后端口必须回 -1");
    }
}
