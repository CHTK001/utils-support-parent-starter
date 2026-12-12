package com.chua.acme.support;

import com.chua.alibaba.support.cas.AlibabaCasProvider;
import com.chua.common.support.network.ssl.AcmeProvider;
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
 * {@link AcmeProvider} 门户测试：双实现注册与无连接显式降级。
 *
 * <p>门户入口 = SPI 按名取 {@code acme4j}/{@code cas} 实现。真实证书申请
 * 需 ACME 服务器/云凭据与 DNS 验证（C 级），本类只断言离线可证结论：
 * 注册表含 ACME4J/CAS、未知实现回 {@code null}、未 {@code connect} 时
 * {@code getValidationInfo} 回空列表、acme4j 账户私钥为 {@code null}、
 * 吊销显式回 {@code false}——均不得谎报成功或伪造证书材料。</p>
 */
class AcmeProviderTest {

    @Test
    void bothProvidersAreRegistered() {
        Set<String> names = ServiceProvider.of(AcmeProvider.class).getExtensions();
        assertTrue(names.contains("ACME4J"), "注册表必须含 ACME4J，实际 " + names);
        assertTrue(names.contains("CAS"), "注册表必须含 CAS，实际 " + names);

        AcmeProvider acme4j = ServiceProvider.of(AcmeProvider.class).getExtension("acme4j");
        AcmeProvider cas = ServiceProvider.of(AcmeProvider.class).getExtension("cas");
        assertNotNull(acme4j);
        assertNotNull(cas);
        assertEquals(Acme4jProvider.class, acme4j.getClass());
        assertEquals(AlibabaCasProvider.class, cas.getClass());
        assertNull(ServiceProvider.of(AcmeProvider.class).getExtension("no-such-acme"),
                "未知实现必须返回 null");
    }

    @Test
    void unconnectedAcme4jDegradesExplicitly() {
        AcmeProvider provider = new Acme4jProvider();
        assertTrue(provider.getValidationInfo(List.of("example.com"), "dns-01").isEmpty(),
                "未连接时验证信息必须回空列表，不得伪造验证材料");
        assertNull(provider.getAccountPrivateKeyPem(),
                "未连接时账户私钥必须为 null，不得伪造密钥");
        assertFalse(provider.revokeCertificate("-----BEGIN CERTIFICATE-----"),
                "未连接时吊销必须显式回 false，不得谎报成功");
    }

    @Test
    void unconnectedCasDegradesExplicitly() {
        AcmeProvider provider = new AlibabaCasProvider();
        assertTrue(provider.getValidationInfo(List.of("example.com"), "dns-01").isEmpty(),
                "未连接时 CAS 验证信息必须回空列表，不得伪造验证材料");
    }
}
