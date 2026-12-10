package com.chua.common.support.network.portal;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.filter.BasicAuthServerFilter;
import com.chua.common.support.network.server.filter.BearerTokenServerFilter;
import com.chua.common.support.network.server.filter.CorsServerFilter;
import com.chua.common.support.network.server.filter.EndServerFilter;
import com.chua.common.support.network.server.filter.FirewallServerFilter;
import com.chua.common.support.network.server.filter.GzipServerFilter;
import com.chua.common.support.network.server.filter.HealthCheckServerFilter;
import com.chua.common.support.network.server.filter.IpServerFilter;
import com.chua.common.support.network.server.filter.MockServerFilter;
import com.chua.common.support.network.server.filter.RealIpServerFilter;
import com.chua.common.support.network.server.filter.RequestIdServerFilter;
import com.chua.common.support.network.server.filter.SecurityHeadersServerFilter;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.network.server.filter.ServerFilterChain;
import com.chua.common.support.network.server.filter.ServerFilterConfig;
import com.chua.common.support.network.server.filter.ServerFilterManager;
import com.chua.common.support.network.server.filter.UrlMappingServerFilter;
import com.chua.common.support.network.server.request.AbstractServerRequest;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ServerFilter} 门户测试。
 *
 * <p>只经门户入口验证：SPI 目录（两种取用形态：无参构造走 {@code getExtension}，
 * 必须带构造参数的走 {@code getNewExtension(name, args...)}）、真实
 * {@link ServerFilterManager} + {@link ServerFilterChain} 上的执行结果。
 * 请求/响应使用本测试提供的契约替身（不属于产品逻辑），断言全部落在业务结论上。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ServerFilterPortalTest {

    /**
     * 门户目录中必须存在的过滤器名（与 common-starter 包树扫描结果一致）。
     */
    private static final Set<String> EXPECTED_NAMES = Set.of(
            "ACCESSLOG", "AI_TOKEN", "BASIC-AUTH", "BEARER-TOKEN", "BENCHMARKREPORT",
            "BOT-SNIFF", "CIRCUIT-BREAKER", "CORS", "FIREWALL", "GZIP", "HEALTHCHECK",
            "INVOKER_INJECT", "IP", "IPC", "METRICSENDPOINT", "MOCK", "RATELIMIT",
            "REAL-IP", "REQUEST-REWRITE", "REQUESTID", "REQUESTTIMEOUT", "RESPONSEREWRITE",
            "SECURITYHEADERS", "SERVICEDISCOVERY", "SHELL-URL-MAPPING", "TRACING", "URL-MAPPING");

    /**
     * 只有带参构造的过滤器：门户入口是 {@code getNewExtension(name, args...)}。
     */
    private static final Map<String, Object[]> ARG_ONLY = new LinkedHashMap<>();

    static {
        ARG_ONLY.put("IPC", new Object[]{new com.chua.common.support.objects.DefaultObjectContext()});
        ARG_ONLY.put("SHELL-URL-MAPPING", new Object[]{new com.chua.common.support.objects.DefaultObjectContext()});
        ARG_ONLY.put("REQUESTTIMEOUT", new Object[]{1000L});
        ARG_ONLY.put("SERVICEDISCOVERY", new Object[]{"default"});
        ARG_ONLY.put("RATELIMIT", new Object[]{"ip", 10.0});
        ARG_ONLY.put("AI_TOKEN", new Object[]{null});
        ARG_ONLY.put("BENCHMARKREPORT", new Object[]{
                new com.chua.common.support.network.server.ServerMetrics(),
                new ServerSetting.ManagementConfig()});
        ARG_ONLY.put("METRICSENDPOINT", new Object[]{
                new com.chua.common.support.network.server.ServerMetrics(),
                new ServerSetting.ManagementConfig()});
    }

    /**
     * SPI 目录：27 个注册名齐全，且每个名字都能映射到实现类。
     */
    @Test
    void spiCatalogRegistersEveryServerFilter() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        Set<String> names = provider.getExtensions();
        assertEquals(27, names.size(), "ServerFilter 注册名数量: " + names);
        assertTrue(names.containsAll(EXPECTED_NAMES), "缺少注册名: " + difference(EXPECTED_NAMES, names));

        Map<?, ?> types = provider.listType();
        assertEquals(27, types.size(), "listType 必须与 getExtensions 同口径");
        for (String name : names) {
            assertNotNull(provider.getDefinition(name), "缺少服务定义: " + name);
            assertNotNull(provider.getDefinition(name).getImplClass(), "定义缺少实现类: " + name);
        }
    }

    /**
     * 形态①：无参构造的实现，{@code getExtension(name)} 必须拿到实例。
     */
    @Test
    void noArgFiltersAreResolvableThroughGetExtension() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        List<String> resolved = new ArrayList<>();
        for (String name : provider.getExtensions()) {
            if (ARG_ONLY.containsKey(name)) {
                continue;
            }
            ServerFilter filter = provider.getExtension(name);
            assertNotNull(filter, "无参实现必须能取到实例: " + name);
            assertTrue(filter.getClass().getName().toLowerCase().contains("serverfilter")
                            || filter.getClass().getSimpleName().endsWith("ServerFilter"),
                    "实现类命名不符合过滤器约定: " + filter.getClass().getName());
            resolved.add(name);
        }
        assertEquals(19, resolved.size(), "无参可解析的过滤器数量: " + resolved);
    }

    /**
     * 形态②：必须带构造参数的实现，{@code getExtension} 恒为 null 是设计，
     * 正确入口是 {@code getNewExtension(name, args...)}。
     */
    @Test
    void argOnlyFiltersRequireConstructorArgs() {
        ServiceProvider<ServerFilter> provider = ServiceProvider.of(ServerFilter.class);
        for (Map.Entry<String, Object[]> entry : ARG_ONLY.entrySet()) {
            String name = entry.getKey();
            assertNull(provider.getExtension(name), "带参实现不得用 getExtension 取: " + name);
            ServerFilter created = provider.getNewExtension(name, entry.getValue());
            assertNotNull(created, "getNewExtension 必须能创建: " + name);
        }
        // 带参实现里最典型的一个：实例的类型必须是注册的实现类
        ServerFilter timeout = provider.getNewExtension("REQUESTTIMEOUT", 500L);
        assertEquals("com.chua.common.support.network.server.filter.RequestTimeoutServerFilter",
                timeout.getClass().getName());
    }

    /**
     * 协议支持面：空数组表示所有协议，声明名单的只对名单生效（KCP 视同 UDP）。
     */
    @Test
    void protocolSupportMatrixMatchesDeclarations() {
        ServerFilter cors = new CorsServerFilter();
        assertTrue(cors.supportProtocol(ProtocolType.HTTP));
        assertFalse(cors.supportProtocol(ProtocolType.UDP));

        ServerFilter ip = new IpServerFilter();
        assertTrue(ip.supportProtocol(ProtocolType.UDP), "空数组表示全部协议");
        assertTrue(ip.supportProtocol(ProtocolType.HTTP));

        // 管理器按协议过滤静态注册
        ServerFilterManager udpManager = new ServerFilterManager(ProtocolType.UDP);
        udpManager.addFilter(new CorsServerFilter());
        assertTrue(udpManager.getStaticFilters().isEmpty(), "HTTP 专属过滤器不得进入 UDP 链");

        ServerFilterManager httpManager = new ServerFilterManager(ProtocolType.HTTP);
        httpManager.addFilter(new CorsServerFilter());
        assertEquals(1, httpManager.getStaticFilters().size());
    }

    /**
     * 过滤器链：按 order 升序执行，末端的处理器最后执行一次。
     */
    @Test
    void chainExecutesFiltersInOrderThenHandler() throws Exception {
        List<String> trace = new ArrayList<>();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(recorder("third", 30, trace));
        manager.addFilter(recorder("first", 10, trace));
        manager.addFilter(recorder("second", 20, trace));

        List<String> orders = new ArrayList<>();
        for (ServerFilter filter : manager.getMergedFilters()) {
            orders.add(filter.getFilterId());
        }
        assertEquals(List.of("first", "second", "third"), orders, "链顺序必须按 getOrder 升序");

        AtomicInteger handled = new AtomicInteger();
        ServerFilterChain chain = manager.buildChain((request, response) -> {
            trace.add("handler");
            handled.incrementAndGet();
        });
        chain.doFilter(request("/api/x"), response());
        assertEquals(List.of("first", "second", "third", "handler"), trace);
        assertEquals(1, handled.get());
    }

    /**
     * 热启停：{@code isEnabled()==false} 的过滤器必须被链跳过。
     */
    @Test
    void disabledFilterIsSkippedByChain() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ServerFilter filter = new ServerFilter() {
            @Override
            public void doFilter(ServerRequest request, ServerResponse response, ServerFilterChain chain)
                    throws Exception {
                calls.incrementAndGet();
                chain.doFilter(request, response);
            }

            @Override
            public boolean isEnabled() {
                return false;
            }
        };
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(filter);
        manager.buildChain(null).doFilter(request("/x"), response());
        assertEquals(0, calls.get());
    }

    /**
     * {@link RequestIdServerFilter}：生成 32 位十六进制 ID，写入属性与响应头；客户端传入时沿用。
     */
    @Test
    void requestIdIsGeneratedOrPropagated() throws Exception {
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(new RequestIdServerFilter());

        RecordingRequest generated = request("/api/x");
        RecordingResponse response = response();
        manager.buildChain(null).doFilter(generated, response);

        String requestId = response.getHeader("X-Request-Id");
        assertNotNull(requestId);
        assertEquals(32, requestId.length());
        assertTrue(requestId.matches("[0-9a-f]{32}"), "必须是 32 位小写十六进制: " + requestId);
        assertEquals(requestId, RequestIdServerFilter.getRequestId(generated), "属性必须与响应头一致");

        RecordingRequest propagated = request("/api/x");
        propagated.header("X-Request-Id", "client-trace-1");
        RecordingResponse second = response();
        manager.buildChain(null).doFilter(propagated, second);
        assertEquals("client-trace-1", second.getHeader("X-Request-Id"));
    }

    /**
     * {@link RealIpServerFilter}：X-Forwarded-For 取第一个有效项，退化到 X-Real-IP，都没有则不写属性。
     */
    @Test
    void realIpResolvesProxyHeaders() throws Exception {
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(new RealIpServerFilter());

        RecordingRequest forwarded = request("/api/x");
        forwarded.header("X-Forwarded-For", "unknown, 10.1.2.3, 10.9.9.9");
        manager.buildChain(null).doFilter(forwarded, response());
        assertEquals("10.1.2.3", forwarded.getAttribute(RealIpServerFilter.ATTR_REAL_IP));

        RecordingRequest realIp = request("/api/x");
        realIp.header("X-Real-IP", " 172.16.1.9 ");
        manager.buildChain(null).doFilter(realIp, response());
        assertEquals("172.16.1.9", realIp.getAttribute(RealIpServerFilter.ATTR_REAL_IP));

        RecordingRequest plain = request("/api/x");
        manager.buildChain(null).doFilter(plain, response());
        assertNull(plain.getAttribute(RealIpServerFilter.ATTR_REAL_IP));
        assertEquals("10.0.0.1", RealIpServerFilter.getRealIp(plain), "无代理头时回落 remoteAddress");
    }

    /**
     * {@link IpServerFilter}：黑名单拒绝 403 并终止链，白名单只放行名单内。
     */
    @Test
    void ipFilterBlocksAndAllowsByList() throws Exception {
        IpServerFilter blacklist = IpServerFilter.blacklist();
        blacklist.addBlacklist("10.0.0.9");
        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(blacklist);
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        RecordingResponse denied = response();
        chain(manager, counter).doFilter(request("/x", "10.0.0.9:5000"), denied);
        assertEquals(403, denied.getStatus());
        assertTrue(denied.isEnded());
        assertEquals(0, handled.get(), "被拒绝的请求不得进入处理器");

        chain(manager, counter).doFilter(request("/x", "10.0.0.8:5000"), response());
        assertEquals(1, handled.get());

        IpServerFilter whitelist = IpServerFilter.whitelist();
        whitelist.addWhitelist("192.168.1.5");
        assertTrue(whitelist.allows("192.168.1.5"));
        assertFalse(whitelist.allows("192.168.1.6"));
    }

    /**
     * {@link FirewallServerFilter}：先判名单（403），再按 IP 令牌桶限流（429）。
     */
    @Test
    void firewallRejectsListedIpAndExceededQuota() throws Exception {
        FirewallServerFilter firewall = new FirewallServerFilter();
        firewall.updateConfig(Map.of("qps", "1", "burst", "1"));
        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(firewall);
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        RecordingResponse first = response();
        chain(manager, counter).doFilter(request("/x", "10.2.2.2:1"), first);
        assertEquals(200, first.getStatus());
        assertEquals(1, handled.get());

        RecordingResponse second = response();
        chain(manager, counter).doFilter(request("/x", "10.2.2.2:1"), second);
        assertEquals(429, second.getStatus(), "同 IP 超出配额必须 429");
        assertTrue(second.isEnded());
        assertEquals(1, handled.get());

        RecordingResponse otherIp = response();
        chain(manager, counter).doFilter(request("/x", "10.2.2.3:1"), otherIp);
        assertEquals(200, otherIp.getStatus(), "限流按 IP 隔离");
        assertEquals(2, handled.get());

        FirewallServerFilter denyList = new FirewallServerFilter();
        denyList.updateConfig(Map.of("mode", "blacklist", "ips", "10.3.3.3"));
        assertTrue(denyList.deniedByList("10.3.3.3"));
        assertFalse(denyList.deniedByList("10.3.3.4"));
    }

    /**
     * {@link CorsServerFilter}：通配回 *、带凭据回显来源、白名单外不回、预检 204 短路。
     */
    @Test
    void corsEchoesOriginAndShortCircuitsPreflight() throws Exception {
        ServerSetting wildcard = ServerSetting.defaults();
        wildcard.getCors().setAllowOrigin(true);
        CorsServerFilter filter = new CorsServerFilter();
        filter.init(config(wildcard));

        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(filter);
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        RecordingRequest plain = request("/api/x");
        plain.header("Origin", "https://a.example");
        RecordingResponse response = response();
        chain(manager, counter).doFilter(plain, response);
        assertEquals("*", response.getHeader("Access-Control-Allow-Origin"));
        assertEquals("Origin", response.getHeader("Vary"));
        assertEquals(1, handled.get());

        ServerSetting credentialed = ServerSetting.defaults();
        credentialed.getCors().setAllowOrigin(true);
        credentialed.getCors().setAllowCredentials(true);
        credentialed.getCors().setAllowedOrigins("https://a.example");
        CorsServerFilter credentialFilter = new CorsServerFilter();
        credentialFilter.init(config(credentialed));
        ServerFilterChain terminal = (req, resp) -> handled.incrementAndGet();

        RecordingRequest allowed = request("/api/x");
        allowed.header("Origin", "https://a.example");
        RecordingResponse allowedResponse = response();
        credentialFilter.doFilter(allowed, allowedResponse, terminal);
        assertEquals("https://a.example", allowedResponse.getHeader("Access-Control-Allow-Origin"),
                "带凭据时通配来源必须回显实际来源，不能回 *");
        assertEquals("true", allowedResponse.getHeader("Access-Control-Allow-Credentials"));

        RecordingRequest foreign = request("/api/x");
        foreign.header("Origin", "https://evil.example");
        RecordingResponse foreignResponse = response();
        credentialFilter.doFilter(foreign, foreignResponse, terminal);
        assertNull(foreignResponse.getHeader("Access-Control-Allow-Origin"), "白名单外不得回 CORS 头");

        RecordingRequest preflight = request("/api/x");
        preflight.method = HttpMethod.OPTIONS;
        preflight.header("Origin", "https://a.example");
        preflight.header("Access-Control-Request-Method", "POST");
        RecordingResponse preflightResponse = response();
        int handledBeforePreflight = handled.get();
        credentialFilter.doFilter(preflight, preflightResponse, terminal);
        assertEquals(204, preflightResponse.getStatus());
        assertTrue(preflightResponse.isEnded(), "预检必须短路，不进入处理器");
        assertEquals(handledBeforePreflight, handled.get());
    }

    /**
     * {@link GzipServerFilter}：达到阈值且客户端声明 gzip 才压缩，并补 Vary。
     */
    @Test
    void gzipCompressesOnlyNegotiatedLargeBodies() throws Exception {
        ServerSetting setting = ServerSetting.defaults();
        setting.setGzipEnabled(true);
        setting.setGzipMinSize(64);
        setting.setGzipLevel(6);

        GzipServerFilter filter = new GzipServerFilter();
        filter.init(config(setting));

        String payload = "x".repeat(4096);
        ServerFilterChain body = filterChain(response -> response.setBody(payload), filter);

        RecordingRequest negotiated = request("/api/x");
        negotiated.header("Accept-Encoding", "br, gzip");
        RecordingResponse compressed = response();
        body.doFilter(negotiated, compressed);
        assertEquals("gzip", compressed.getHeader("Content-Encoding"));
        assertEquals("Accept-Encoding", compressed.getHeader("Vary"));
        assertTrue(compressed.getBody().length < payload.length(), "压缩后必须变小");
        assertEquals(payload, gunzip(compressed.getBody()));

        RecordingRequest noNegotiation = request("/api/x");
        RecordingResponse untouched = response();
        body.doFilter(noNegotiation, untouched);
        assertNull(untouched.getHeader("Content-Encoding"));
        assertEquals(payload, new String(untouched.getBody(), StandardCharsets.UTF_8));

        GzipServerFilter smallFilter = new GzipServerFilter();
        smallFilter.init(config(setting));
        ServerFilterChain smallChain = filterChain(response -> response.setBody("tiny"), smallFilter);
        RecordingRequest tiny = request("/api/x");
        tiny.header("Accept-Encoding", "gzip");
        RecordingResponse tinyResponse = response();
        smallChain.doFilter(tiny, tinyResponse);
        assertNull(tinyResponse.getHeader("Content-Encoding"), "低于阈值不得压缩");
        assertEquals("tiny", new String(tinyResponse.getBody(), StandardCharsets.UTF_8));
    }

    /**
     * {@link BasicAuthServerFilter} / {@link BearerTokenServerFilter}：未配置放行，配置后失败 401。
     */
    @Test
    void authFiltersChallengeWhenConfigured() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager authManager = new ServerFilterManager(ProtocolType.HTTP);
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        BasicAuthServerFilter unconfigured = new BasicAuthServerFilter();
        unconfigured.doFilter(request("/x"), response(), chain(authManager, counter));
        assertEquals(1, handled.get(), "未配置凭据必须放行");

        BasicAuthServerFilter basic = new BasicAuthServerFilter("admin", "secret");
        RecordingRequest wrong = request("/x");
        wrong.header("Authorization", "Basic " + base64("admin:bad"));
        RecordingResponse denied = response();
        basic.doFilter(wrong, denied, chain(authManager, counter));
        assertEquals(401, denied.getStatus());
        assertTrue(denied.getHeader("WWW-Authenticate").startsWith("Basic realm="));
        assertTrue(denied.isEnded());
        assertEquals(1, handled.get());

        RecordingRequest correct = request("/x");
        correct.header("Authorization", "Basic " + base64("admin:secret"));
        basic.doFilter(correct, response(), chain(authManager, counter));
        assertEquals(2, handled.get());

        BearerTokenServerFilter bearer = new BearerTokenServerFilter("token-1");
        RecordingRequest badToken = request("/x");
        badToken.header("Authorization", "Bearer nope");
        RecordingResponse bearerDenied = response();
        bearer.doFilter(badToken, bearerDenied, chain(authManager, counter));
        assertEquals(401, bearerDenied.getStatus());
        assertTrue(bearerDenied.getHeader("WWW-Authenticate").startsWith("Bearer realm="));

        RecordingRequest goodToken = request("/x");
        goodToken.header("Authorization", "Bearer token-1");
        bearer.doFilter(goodToken, response(), chain(authManager, counter));
        assertEquals(3, handled.get());
    }

    /**
     * {@link HealthCheckServerFilter}：探针路径直接 200 OK，其它路径放行。
     */
    @Test
    void healthCheckShortCircuitsProbePaths() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(new HealthCheckServerFilter());
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        RecordingResponse probe = response();
        chain(manager, counter).doFilter(request("/ping"), probe);
        assertEquals(200, probe.getStatus());
        assertEquals("OK", new String(probe.getBody(), StandardCharsets.UTF_8));
        assertTrue(probe.isEnded());
        assertEquals(0, handled.get(), "探针不得进入业务处理器");

        chain(manager, counter).doFilter(request("/api/business"), response());
        assertEquals(1, handled.get());
    }

    /**
     * {@link MockServerFilter}：命中规则返回固定响应，未命中回兜底状态且不转发。
     */
    @Test
    void mockFilterServesRulesAndFallback() throws Exception {
        MockServerFilter filter = new MockServerFilter();
        filter.updateConfig(Map.of(
                "rules", "/api/demo = 200|application/json|{\"ok\":true}\n/api/n/* = 201|text/plain|created",
                "defaultStatus", "404"));

        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(filter);
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        RecordingResponse hit = response();
        chain(manager, counter).doFilter(request("/api/demo"), hit);
        assertEquals(200, hit.getStatus());
        assertEquals("application/json", hit.getContentType());
        assertEquals("{\"ok\":true}", new String(hit.getBody(), StandardCharsets.UTF_8));

        RecordingResponse singleSegment = response();
        chain(manager, counter).doFilter(request("/api/n/42"), singleSegment);
        assertEquals(201, singleSegment.getStatus());
        assertEquals("created", new String(singleSegment.getBody(), StandardCharsets.UTF_8));

        RecordingResponse deep = response();
        chain(manager, counter).doFilter(request("/api/n/42/extra"), deep);
        assertEquals(404, deep.getStatus(), "单段通配不得跨目录");
        assertEquals(0, handled.get(), "Mock 命中/兜底都不得转发");
    }

    /**
     * {@link SecurityHeadersServerFilter}：默认三条安全头，HSTS 只在启用时附加。
     */
    @Test
    void securityHeadersAreAppliedConditionally() throws Exception {
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(new SecurityHeadersServerFilter(false));
        RecordingResponse plain = response();
        manager.buildChain(null).doFilter(request("/x"), plain);
        assertEquals("nosniff", plain.getHeader("X-Content-Type-Options"));
        assertEquals("DENY", plain.getHeader("X-Frame-Options"));
        assertEquals("strict-origin-when-cross-origin", plain.getHeader("Referrer-Policy"));
        assertNull(plain.getHeader("Strict-Transport-Security"));

        ServerFilterManager hstsManager = new ServerFilterManager(ProtocolType.HTTP);
        hstsManager.addFilter(new SecurityHeadersServerFilter(true));
        RecordingResponse hsts = response();
        hstsManager.buildChain(null).doFilter(request("/x"), hsts);
        assertEquals("max-age=31536000; includeSubDomains", hsts.getHeader("Strict-Transport-Security"));
    }

    /**
     * {@link UrlMappingServerFilter}：命中路由交给处理器，未命中放行。
     */
    @Test
    void urlMappingDispatchesToRegisteredHandler() throws Exception {
        UrlMappingServerFilter mapping = new UrlMappingServerFilter();
        assertTrue(mapping instanceof EndServerFilter);
        mapping.route("/hello", (request, response) -> response.end("hello-body"));
        assertEquals(1, mapping.routeCount());

        AtomicInteger handled = new AtomicInteger();
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        manager.addFilter(mapping);
        com.chua.common.support.network.server.handler.ServerHandler counter =
                (request, response) -> handled.incrementAndGet();

        RecordingResponse hit = response();
        chain(manager, counter).doFilter(request("/hello"), hit);
        assertEquals("hello-body", new String(hit.getBody(), StandardCharsets.UTF_8));
        assertEquals(0, handled.get(), "命中路由后不得再走末端处理器");

        RecordingResponse miss = response();
        chain(manager, counter).doFilter(request("/other"), miss);
        assertEquals(1, handled.get());
    }

    /**
     * 管理器缓存：增删过滤器后 {@code getMergedFilters} 必须反映最新集合。
     */
    @Test
    void mergedFiltersFollowAddAndRemove() {
        ServerFilterManager manager = new ServerFilterManager(ProtocolType.HTTP);
        ServerFilter first = new RequestIdServerFilter();
        manager.addFilter(first);
        assertEquals(1, manager.getMergedFilters().size());
        manager.removeFilter(first);
        assertTrue(manager.getMergedFilters().isEmpty());
        manager.addFilter(new GzipServerFilter());
        manager.clear();
        assertTrue(manager.getMergedFilters().isEmpty());
    }

    // ==================== 测试替身与工具 ====================

    /**
     * 记录调用顺序的过滤器。
     *
     * @param id    标识
     * @param order 顺序
     * @param trace 调用轨迹
     * @return 过滤器
     */
    private static ServerFilter recorder(String id, int order, List<String> trace) {
        return new ServerFilter() {
            @Override
            public void doFilter(ServerRequest request, ServerResponse response, ServerFilterChain chain)
                    throws Exception {
                trace.add(id);
                chain.doFilter(request, response);
            }

            @Override
            public int getOrder() {
                return order;
            }

            @Override
            public String getFilterId() {
                return id;
            }
        };
    }

    /**
     * 构造「先执行过滤器、末端写响应体」的链。
     *
     * @param writer 响应写入器
     * @param filter 过滤器
     * @return 链
     */
    private static ServerFilterChain filterChain(java.util.function.Consumer<ServerResponse> writer,
                                                 ServerFilter filter) {
        return (request, response) -> {
            filter.doFilter(request, response, (req, resp) -> writer.accept(resp));
        };
    }

    /**
     * 为单次请求构建过滤器链（{@link ServerFilterChain} 是单次使用对象，不可跨请求复用）。
     *
     * @param manager 过滤器管理器
     * @param handler 末端处理器，可为 null
     * @return 新的链
     */
    private static ServerFilterChain chain(ServerFilterManager manager,
                                           com.chua.common.support.network.server.handler.ServerHandler handler) {
        return manager.buildChain(handler);
    }

    private static ServerFilterConfig config(ServerSetting setting) {
        return new ServerFilterConfig() {
            @Override
            public String getFilterName() {
                return "test-filter";
            }

            @Override
            public String getInitParameter(String name) {
                return null;
            }

            @Override
            public Map<String, String> getInitParameters() {
                return Map.of();
            }

            @Override
            public ServerSetting getServerSetting() {
                return setting;
            }
        };
    }

    private static RecordingRequest request(String path) {
        return request(path, "10.0.0.1:12345");
    }

    private static RecordingRequest request(String path, String remoteAddress) {
        RecordingRequest request = new RecordingRequest();
        request.path = path;
        request.uri = path;
        request.remoteAddress = remoteAddress;
        return request;
    }

    private static RecordingResponse response() {
        return new RecordingResponse();
    }

    private static String base64(String text) {
        return java.util.Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String gunzip(byte[] data) throws Exception {
        try (GZIPInputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Set<String> difference(Set<String> expected, Set<String> actual) {
        Set<String> missing = new java.util.LinkedHashSet<>(expected);
        missing.removeAll(actual);
        return missing;
    }

    /**
     * 请求契约替身：只承载本测试需要的请求数据。
     */
    static final class RecordingRequest extends AbstractServerRequest {
        private final HttpHeader headers = HttpHeader.create();
        private final Map<String, String> params = new LinkedHashMap<>();
        private String path;
        private String uri;
        private String remoteAddress;
        HttpMethod method = HttpMethod.GET;

        void header(String name, String value) {
            headers.add(name, value);
        }

        @Override
        public String getUri() {
            return uri;
        }

        @Override
        public String getPath() {
            return path;
        }

        @Override
        public HttpMethod getMethod() {
            return method;
        }

        @Override
        public String getHeader(String name) {
            String direct = headers.get(name);
            if (direct != null) {
                return direct;
            }
            for (Map.Entry<String, String> entry : headers.toMap().entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
            return null;
        }

        @Override
        public HttpHeader getHeaders() {
            return headers;
        }

        @Override
        public Map<String, String> getParams() {
            return params;
        }

        @Override
        public String getRemoteAddress() {
            return remoteAddress;
        }

        @Override
        public int getRemotePort() {
            return 0;
        }
    }

    /**
     * 响应契约替身：记录状态、头、体与终止状态。
     */
    static final class RecordingResponse implements ServerResponse {
        private final Map<String, String> headers = new LinkedHashMap<>();
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private byte[] body = new byte[0];
        private String contentType;
        private int status = 200;
        private boolean ended;

        @Override
        public ServerResponse setStatus(int statusCode) {
            this.status = statusCode;
            return this;
        }

        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public ServerResponse setHeader(String name, String value) {
            headers.put(name, value);
            return this;
        }

        @Override
        public String getHeader(String name) {
            String direct = headers.get(name);
            if (direct != null) {
                return direct;
            }
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
            return null;
        }

        @Override
        public HttpHeader getHeaders() {
            HttpHeader header = HttpHeader.create();
            headers.forEach(header::add);
            return header;
        }

        @Override
        public ServerResponse setContentType(String type) {
            this.contentType = type;
            return this;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public ServerResponse setBody(byte[] bytes) {
            this.body = bytes == null ? new byte[0] : bytes;
            return this;
        }

        @Override
        public ServerResponse setBody(String text) {
            return setBody(text == null ? null : text.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public byte[] getBody() {
            return body;
        }

        @Override
        public OutputStream getOutputStream() {
            return out;
        }

        @Override
        public ServerResponse sendRedirect(String location) {
            headers.put("Location", location);
            return this;
        }

        @Override
        public ServerResponse sendError(int statusCode, String message) {
            this.status = statusCode;
            return setBody(message);
        }

        @Override
        public void flush() {
        }

        @Override
        public boolean isCommitted() {
            return ended;
        }

        @Override
        public boolean isEnded() {
            return ended;
        }

        @Override
        public ServerResponse reset() {
            headers.clear();
            body = new byte[0];
            status = 200;
            ended = false;
            return this;
        }

        @Override
        public void end() {
            this.ended = true;
        }

        @Override
        public void writeRaw(byte[] bytes) {
            out.writeBytes(bytes);
        }
    }
}
