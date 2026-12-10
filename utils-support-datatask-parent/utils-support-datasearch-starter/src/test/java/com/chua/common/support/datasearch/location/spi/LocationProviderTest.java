package com.chua.common.support.datasearch.location.spi;

import com.chua.common.support.datasearch.location.spi.impl.IpApiLocationProvider;

import com.chua.common.support.datasearch.location.spi.LocationProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IpApiLocationProvider} 单元测试：名称、SPI 注册、
 * 客户端 IP 解析（各请求头优先级、大小写不敏感、unknown 跳过、
 * 空参数回退）与空 IP 守卫。
 *
 * <p>离线口径：{@code resolveClientIp} 为接口默认纯函数，空 IP 守卫不触发网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class LocationProviderTest {

    /**
     * 请求头全部缺失或为 unknown 时回退 remoteAddr。
     */
    @Test
    void resolveClientIpFallsBackToRemoteAddr() {
        IpApiLocationProvider provider = new IpApiLocationProvider();

        assertEquals("1.2.3.4", provider.resolveClientIp(new HashMap<>(), "1.2.3.4"),
                "无有效头时应回退 remoteAddr");
        Map<String, String> unknown = new HashMap<>();
        unknown.put("X-Forwarded-For", "unknown");
        assertEquals("1.2.3.4", provider.resolveClientIp(unknown, "1.2.3.4"),
                "unknown 值应回退 remoteAddr");
    }

    /**
     * 请求头键大小写不敏感。
     */
    @Test
    void resolveClientIpCaseInsensitiveHeader() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("x-forwarded-for", "7.7.7.7");

        assertEquals("7.7.7.7", provider.resolveClientIp(headers, null),
                "小写头名应能被识别");
    }

    /**
     * WL-Proxy-Client-IP 头可解析。
     */
    @Test
    void resolveClientIpFromWlProxyClientIp() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("WL-Proxy-Client-IP", "1.1.1.1");

        assertEquals("1.1.1.1", provider.resolveClientIp(headers, null));
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsIpApi() {
        assertEquals("ip-api", new IpApiLocationProvider().name());
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(LocationProvider.class).getExtensions()
                        .contains("IP-API"),
                "getExtensions 应返回大写注册名集合");
        LocationProvider provider = ServiceProvider.of(LocationProvider.class)
                .getExtension("ip-api");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(IpApiLocationProvider.class, provider);
    }

    /**
     * X-Forwarded-For 多值取第一个。
     */
    @Test
    void resolveClientIpFromXForwardedFor() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Forwarded-For", "1.1.1.1, 2.2.2.2, 3.3.3.3");

        assertEquals("1.1.1.1", provider.resolveClientIp(headers, null), "应取第一个地址");
    }

    /**
     * 全部头为 unknown 且无 remoteAddr 时返回空。
     */
    @Test
    void resolveClientIpAllUnknownReturnsNull() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Forwarded-For", "unknown");
        headers.put("X-Real-IP", "unknown");
        headers.put("Proxy-Client-IP", "unknown");
        headers.put("WL-Proxy-Client-IP", "unknown");

        assertNull(provider.resolveClientIp(headers, null), "全部未知且无远端地址应返回空");
    }

    /**
    * unknown 值跳过，继续尝试后续头。
     */
    @Test
    void resolveClientIpSkipsUnknown() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Forwarded-For", "unknown");
        headers.put("X-Real-IP", "3.3.3.3");

        assertEquals("3.3.3.3", provider.resolveClientIp(headers, null),
                "unknown 应跳过并继续尝试 X-Real-IP");
    }

    /**
    * 空 IP 返回空，不触发定位。
     */
    @Test
    void blankIpReturnsNull() {
        IpApiLocationProvider provider = new IpApiLocationProvider();

        assertNull(provider.locateIp(null), "null IP 应返回空");
        assertNull(provider.locateIp(""), "空 IP 应返回空");
        assertNull(provider.locateIp("   "), "空白 IP 应返回空");
    }

    /**
    * X-Real-IP 头可解析。
     */
    @Test
    void resolveClientIpFromXRealIp() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Real-IP", "4.4.4.4");

        assertEquals("4.4.4.4", provider.resolveClientIp(headers, null));
    }

    /**
    * Proxy-Client-IP 头可解析。
     */
    @Test
    void resolveClientIpFromProxyClientIp() {
        IpApiLocationProvider provider = new IpApiLocationProvider();
        Map<String, String> headers = new HashMap<>();
        headers.put("Proxy-Client-IP", "5.5.5.5");

        assertEquals("5.5.5.5", provider.resolveClientIp(headers, null));
    }

    /**
    * 请求头为 null 时直接回退 remoteAddr。
     */
    @Test
    void resolveClientIpNullHeadersReturnsRemoteAddr() {
        IpApiLocationProvider provider = new IpApiLocationProvider();

        assertEquals("6.6.6.6", provider.resolveClientIp(null, "6.6.6.6"),
                "null 头应直接回退 remoteAddr");
    }
}
