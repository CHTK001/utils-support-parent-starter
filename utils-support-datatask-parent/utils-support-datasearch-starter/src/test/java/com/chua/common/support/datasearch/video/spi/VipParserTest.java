package com.chua.common.support.datasearch.video.spi;

import com.chua.common.support.datasearch.video.model.VipParseResult;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VipParser} 门户测试：经 {@link VipParseService} 按来源选择实现并完成解析。
 *
 * <p>离线口径：direct 解析不触网；json 解析由本机 {@link HttpServer} 桩承接外部接口，
 * 走真实 HTTP 客户端与响应解析，不访问外网、不 mock 产品逻辑。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class VipParserTest {

    private final AtomicReference<String> responseBody = new AtomicReference<>("{}");
    private final AtomicInteger responseStatus = new AtomicInteger(200);
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/video", exchange -> {
            requests.incrementAndGet();
            byte[] body = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(responseStatus.get(), body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String stubUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/video";
    }

    @Test
    void directParserReturnsPlayAddressForDirectUrl() {
        VipParseService service = new VipParseService();
        String url = "https://cdn.example.com/video/movie.mp4";

        VipParseResult result = service.parse("direct", url);

        assertTrue(result.isSuccess(), "直链应解析成功");
        assertEquals(1, result.getPlayAddresses().size(), "应产出 1 个播放地址");
        assertEquals("direct", result.getPlayAddresses().get(0).getVideoPlayAddressCode());
        assertEquals(url, result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());

        assertTrue(service.parse("DIRECT", url).isSuccess(), "来源匹配应大小写不敏感");
    }

    @Test
    void directParserRejectsNonDirectUrl() {
        VipParseResult result = new VipParseService()
                .parse("direct", "https://v.qq.com/x/cover/abc.html");

        assertFalse(result.isSuccess(), "非直链应返回错误");
        assertTrue(result.getErrorMessage().startsWith("非直链格式"), "错误信息应指出非直链");
        assertTrue(result.getPlayAddresses().isEmpty(), "失败结果不应含播放地址");
    }

    @Test
    void blankUrlRejectedWithoutTouchingNetwork() {
        VipParseService service = new VipParseService();
        int before = requests.get();

        for (String source : new String[]{"direct", "json"}) {
            VipParseResult blank = service.parse(source, "  ");
            assertFalse(blank.isSuccess(), "空白 URL 应返回错误: " + source);
            assertEquals("URL 为空", blank.getErrorMessage(), "错误信息应指出 URL 为空");

            VipParseResult nullUrl = service.parse(source, null);
            assertFalse(nullUrl.isSuccess(), "null URL 应返回错误: " + source);
        }
        assertEquals(before, requests.get(), "空白 URL 不得发起 HTTP 请求");
    }

    @Test
    void jsonParserExtractsTopLevelPlayUrlAndTitle() {
        responseStatus.set(200);
        responseBody.set("{\"play_url\":\"https://cdn/a.m3u8\",\"title\":\"示例\"}");

        VipParseResult result = new VipParseService().parse("json", stubUrl());

        assertTrue(result.isSuccess(), "顶层 play_url 应解析成功");
        assertEquals("https://cdn/a.m3u8", result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
        assertEquals("示例", result.getTitle(), "标题应透传");
    }

    @Test
    void jsonParserExtractsNestedDataPlayUrl() {
        responseStatus.set(200);
        responseBody.set("{\"data\":{\"play_url\":{\"url\":\"https://cdn/b.mp4\"}}}");

        VipParseResult result = new VipParseService().parse("json", stubUrl());

        assertTrue(result.isSuccess(), "嵌套 play_url 应解析成功");
        assertEquals("https://cdn/b.mp4", result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
    }

    @Test
    void jsonParserReportsMissingPlayUrl() {
        responseStatus.set(200);
        responseBody.set("{\"title\":\"无地址\"}");

        VipParseResult result = new VipParseService().parse("json", stubUrl());

        assertFalse(result.isSuccess(), "缺播放地址应返回错误");
        assertEquals("无法从 JSON 响应提取播放地址", result.getErrorMessage());
    }

    @Test
    void jsonParserReportsHttpFailure() {
        responseStatus.set(500);
        responseBody.set("{\"error\":\"boom\"}");

        VipParseResult result = new VipParseService().parse("json", stubUrl());

        assertFalse(result.isSuccess(), "非 2xx 响应应返回错误");
        assertEquals("HTTP 500", result.getErrorMessage());
    }

    @Test
    void jsonSourceFamilySelectsJsonParser() {
        responseStatus.set(200);
        responseBody.set("{\"play_url\":\"https://cdn/c.mp4\"}");

        VipParseService service = new VipParseService();
        assertTrue(service.parse("json-api", stubUrl()).isSuccess(), "json-api 应命中 json 解析器");
        assertTrue(service.parse("generic", stubUrl()).isSuccess(), "generic 应命中 json 解析器");
    }
}
