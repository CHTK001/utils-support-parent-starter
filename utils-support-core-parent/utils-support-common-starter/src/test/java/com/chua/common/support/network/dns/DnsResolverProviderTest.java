package com.chua.common.support.network.dns;

import com.chua.common.support.network.client.Client;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DnsResolverProvider} 门户测试：jndi 实现的本机解析。
 *
 * <p>门户入口 = {@link DnsResolverProvider#create(String)}（SPI 按名取实现）；
 * localhost 经系统解析必然可得，不依赖外网。断言落在「注册表、config 链式、
 * localhost A 记录与 resolveFirst、不存在主机返回空列表而不抛错」上。
 * 真实公网域名解析需外网，不在本批范围（标未实测）。</p>
 */
class DnsResolverProviderTest {

    @Test
    void jndiResolverIsRegistered() {
        Set<String> names = ServiceProvider.of(DnsResolverProvider.class).getExtensions();
        assertTrue(names.contains("JNDI"), "注册表必须含 JNDI，实际 " + names);
        DnsResolverProvider resolver = DnsResolverProvider.create("jndi");
        assertNotNull(resolver);
        assertEquals(JndiDnsResolver.class, resolver.getClass());
        assertNull(DnsResolverProvider.create("no-such-resolver"), "未知实现必须返回 null");
    }

    @Test
    void configReturnsSelfForChaining() {
        DnsResolverProvider resolver = DnsResolverProvider.create("jndi");
        DnsConfig cfg = DnsConfig.builder().zoneName("test.local").build();
        assertEquals(resolver, resolver.config(cfg), "config 必须返回自身可链式");
    }

    @Test
    void localhostResolvesToLoopbackWithoutNetwork() {
        DnsResolverProvider resolver = DnsResolverProvider.create("jndi");
        List<DnsRecord> records = resolver.resolveA("localhost");
        assertFalse(records.isEmpty(), "localhost 的 A 记录必须可解析（系统解析，不依赖外网）");
        assertEquals("A", records.get(0).getType());
        assertEquals("127.0.0.1", records.get(0).getContent());
        assertEquals("localhost", records.get(0).getName());
        assertEquals("127.0.0.1", resolver.resolveFirst("localhost", "A"),
                "resolveFirst 必须返回首条内容");
    }

    @Test
    void unresolvableHostReturnsEmptyNotException() {
        DnsResolverProvider resolver = DnsResolverProvider.create("jndi");
        List<DnsRecord> records = resolver.resolve("no-such-host.invalid", "A");
        assertNotNull(records, "解析失败必须返回空列表而不是 null/抛错");
        assertTrue(records.isEmpty(), "不存在的主机必须无记录");
        assertNull(resolver.resolveFirst("no-such-host.invalid", "A"),
                "无记录时 resolveFirst 必须为 null");
    }

    /**
     * jndi 实现必须遵守 common 的 {@link Client} 契约：close 关闭真实 JNDI 上下文并报告不可用，
     * 再次解析懒重建上下文并恢复可用。
     */
    @Test
    void jndiResolverImplementsClientContract() {
        DnsResolverProvider resolver = DnsResolverProvider.create("jndi");
        assertTrue(resolver instanceof Client, "jndi 解析器应实现 common 的 Client 契约，实际 " + resolver.getClass());
        Client client = (Client) resolver;
        assertTrue(client.isConnected(), "刚创建的客户端可继续发起调用");
        assertFalse(resolver.resolveA("localhost").isEmpty(), "先真实解析一次，建立 JNDI 上下文缓存");

        client.close();
        assertFalse(client.isConnected(), "close 后必须报告不可用");

        assertFalse(resolver.resolveA("localhost").isEmpty(), "再次解析应懒重建上下文");
        assertTrue(client.isConnected(), "懒重建后恢复可用");
    }
}
