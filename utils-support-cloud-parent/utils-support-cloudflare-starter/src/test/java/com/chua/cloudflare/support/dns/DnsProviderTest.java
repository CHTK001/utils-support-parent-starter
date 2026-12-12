package com.chua.cloudflare.support.dns;

import com.chua.common.support.network.dns.DnsConfig;
import com.chua.common.support.network.dns.DnsProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DnsProvider} 门户测试：Cloudflare 注册与无凭据显式失败。
 *
 * <p>门户入口 = 接口静态 {@code DnsProvider.create(name)}，内部走 SPI
 * {@code getNewExtension}。Cloudflare 是 C 级（需真实 API Token 与外网），
 * 本类只断言离线可证结论：注册表、未知服务商回 {@code null}、空 token 时
 * 增/查记录显式抛 {@code AuthenticationException} 而不是静默成功。
 * 真实记录增删查需真实凭据，标未实测。</p>
 */
class DnsProviderTest {

    @Test
    void cloudflareIsRegistered() {
        Set<String> names = ServiceProvider.of(DnsProvider.class).getExtensions();
        assertTrue(names.contains("CLOUDFLARE"), "注册表必须含 CLOUDFLARE，实际 " + names);
        DnsProvider provider = DnsProvider.create("cloudflare");
        assertNotNull(provider);
        assertEquals(CloudflareDnsProvider.class, provider.getClass());
    }

    @Test
    void unknownProviderReturnsNull() {
        assertNull(DnsProvider.create("no-such-dns-provider"),
                "未知服务商必须返回 null（契约口径），不得抛异常或伪造实现");
    }

    @Test
    void missingTokenFailsExplicitly() {
        DnsProvider provider = DnsProvider.create("cloudflare");
        assertNotNull(provider);
        // Cloudflare 在 config() 构造客户端时就校验 token：空 token 在配置期显式失败
        RuntimeException configFailure = assertThrows(RuntimeException.class,
                () -> provider.config(DnsConfig.builder().build()),
                "空 token 配置必须在 config 期显式失败");
        assertTrue(configFailure.getMessage().toLowerCase().contains("token"),
                "失败信息必须点名 token 缺失，实际 " + configFailure.getMessage());
    }
}
