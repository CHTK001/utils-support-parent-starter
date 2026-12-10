package com.chua.common.support.datasearch.video.spi;

import com.chua.common.support.datasearch.video.model.VipParseRequest;
import com.chua.common.support.datasearch.video.model.VipParseResult;
import com.chua.common.support.datasearch.video.spi.impl.DirectVipParser;
import com.chua.common.support.datasearch.video.spi.impl.JsonApiVipParser;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VipParser} 门户测试：经 SPI 入口覆盖全部实现
 * （direct 直链判定、json JSON API），以及空白 URL 守卫与 supports 家族口径。
 *
 * <p>离线口径：直链解析不触网，JSON 解析走私有纯函数反射，不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class VipParserTest {

    /**
     * SPI 注册：索引含 2 个实现（direct / json）。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(VipParser.class).getExtensions();

        assertEquals(Set.of("DIRECT", "JSON"), names, "应注册 direct 与 json 两个解析器");
        assertNotNull(ServiceProvider.of(VipParser.class).getExtension("direct"));
        assertNotNull(ServiceProvider.of(VipParser.class).getExtension("json"));
    }

    /**
     * direct：非直链 URL 返回错误。
     */
    @Test
    void directNonDirectUrlReturnsError() {
        VipParseResult result = new DirectVipParser()
                .parse(new VipParseRequest("https://v.qq.com/x/cover/abc.html", "direct"));

        assertFalse(result.isSuccess(), "非直链应返回错误");
        assertTrue(result.getErrorMessage().startsWith("非直链格式"), "错误信息应指出非直链");
        assertTrue(result.getPlayAddresses().isEmpty(), "失败结果不应含播放地址");
    }

    /**
     * direct：supports 默认实现大小写不敏感。
     */
    @Test
    void directSupportsMatchesNameCaseInsensitively() {
        DirectVipParser parser = new DirectVipParser();

        assertTrue(parser.supports("direct"), "小写应匹配");
        assertTrue(parser.supports("DIRECT"), "大写应匹配");
        assertTrue(parser.supports("Direct"), "混合大小写应匹配");
        assertFalse(parser.supports("json"), "其它来源不应匹配");
    }

    /**
     * direct：name() 返回注册名。
     */
    @Test
    void directNameReturnsDirect() {
        assertEquals("direct", new DirectVipParser().name());
    }

    /**
     * direct：直链 URL 解析成功并产出播放地址。
     */
    @Test
    void directUrlParsedSuccessfully() {
        String url = "https://cdn.example.com/video/movie.mp4";

        VipParseResult result = new DirectVipParser().parse(new VipParseRequest(url, "direct"));

        assertTrue(result.isSuccess(), "直链应解析成功");
        assertEquals(1, result.getPlayAddresses().size(), "应产出 1 个播放地址");
        assertEquals("direct", result.getPlayAddresses().get(0).getVideoPlayAddressCode());
        assertEquals(url, result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
    }

    /**
     * json：supports 覆盖 json 家族。
     */
    @Test
    void jsonSupportsJsonFamily() {
        JsonApiVipParser parser = new JsonApiVipParser();

        assertTrue(parser.supports("json"), "json 应支持");
        assertTrue(parser.supports("json-api"), "json-api 应支持");
        assertTrue(parser.supports("generic"), "generic 应支持");
        assertFalse(parser.supports("direct"), "direct 不应支持");
    }

    /**
     * json：name() 返回注册名。
     */
    @Test
    void jsonNameReturnsJson() {
        assertEquals("json", new JsonApiVipParser().name());
    }

    /**
     * 两个实现：空白 URL 均返回错误且不触网。
     */
    @Test
    void blankUrlReturnsErrorForAllParsers() {
        for (VipParser parser : new VipParser[]{new DirectVipParser(), new JsonApiVipParser()}) {
            VipParseResult blank = parser.parse(new VipParseRequest("  ", parser.name()));
            assertFalse(blank.isSuccess(), "空白 URL 应返回错误: " + parser.name());
            assertEquals("URL 为空", blank.getErrorMessage(), "错误信息应指出 URL 为空");

            VipParseResult nullUrl = parser.parse(new VipParseRequest(null, parser.name()));
            assertFalse(nullUrl.isSuccess(), "null URL 应返回错误: " + parser.name());
        }
    }

    /**
     * json：缺少播放地址的响应返回错误。
     */
    @Test
    void jsonParseMissingPlayUrlReturnsError() throws Exception {
        VipParseResult result = invokeParseJson("{\"title\":\"无地址\"}");

        assertFalse(result.isSuccess(), "缺播放地址应返回错误");
        assertEquals("无法从 JSON 响应提取播放地址", result.getErrorMessage());
    }

    /**
     * json：顶层 play_url 可解析。
     */
    @Test
    void jsonParseTopLevelPlayUrl() throws Exception {
        VipParseResult result = invokeParseJson(
                "{\"play_url\":\"https://cdn/a.m3u8\",\"title\":\"示例\"}");

        assertTrue(result.isSuccess(), "顶层 play_url 应解析成功");
        assertEquals("https://cdn/a.m3u8", result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
        assertEquals("示例", result.getTitle(), "标题应透传");
    }

    /**
     * json：嵌套 data.play_url.url 可解析。
     */
    @Test
    void jsonParseNestedDataPlayUrl() throws Exception {
        VipParseResult result = invokeParseJson(
                "{\"data\":{\"play_url\":{\"url\":\"https://cdn/b.mp4\"}}}");

        assertTrue(result.isSuccess(), "嵌套 play_url 应解析成功");
        assertEquals("https://cdn/b.mp4", result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
    }

    /**
     * 反射调用 json 私有 parseJsonResponse(JsonNode, String)。
     *
     * @param body JSON 响应体
     * @return 解析结果
     */
    private static VipParseResult invokeParseJson(String body) throws Exception {
        JsonNode root = Json.parse(body);
        Method method = JsonApiVipParser.class.getDeclaredMethod("parseJsonResponse",
                JsonNode.class, String.class);
        method.setAccessible(true);
        return (VipParseResult) method.invoke(new JsonApiVipParser(), root, "https://api/x");
    }
}
