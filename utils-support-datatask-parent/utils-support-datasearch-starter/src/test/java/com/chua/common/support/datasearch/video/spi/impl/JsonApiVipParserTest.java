package com.chua.common.support.datasearch.video.spi.impl;

import com.chua.common.support.datasearch.video.model.VipParseRequest;
import com.chua.common.support.datasearch.video.model.VipParseResult;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JsonApiVipParser} 单元测试：名称、supports 家族、JSON 响应解析
 * （顶层 / 嵌套 / 缺失播放地址）与空白 URL 守卫。
 *
 * <p>离线口径：解析为私有纯函数，经反射断言；不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class JsonApiVipParserTest {

    /**
     * 缺少播放地址的 JSON 返回错误。
     */
    @Test
    void parseMissingPlayUrlReturnsError() throws Exception {
        VipParseResult result = invokeParseJson("{\"title\":\"无地址\"}");

        assertFalse(result.isSuccess(), "缺播放地址应返回错误");
        assertEquals("无法从 JSON 响应提取播放地址", result.getErrorMessage());
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsJson() {
        assertEquals("json", new JsonApiVipParser().name());
    }

    /**
     * 顶层 play_url 可解析。
     */
    @Test
    void parseTopLevelPlayUrl() throws Exception {
        VipParseResult result = invokeParseJson(
                "{\"play_url\":\"https://cdn/a.m3u8\",\"title\":\"示例\"}");

        assertTrue(result.isSuccess(), "顶层 play_url 应解析成功");
        assertEquals("https://cdn/a.m3u8", result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
        assertEquals("示例", result.getTitle(), "标题应透传");
    }

    /**
     * 嵌套 data.play_url 可解析。
     */
    @Test
    void parseNestedDataPlayUrl() throws Exception {
        VipParseResult result = invokeParseJson(
                "{\"data\":{\"play_url\":{\"url\":\"https://cdn/b.mp4\"}}}");

        assertTrue(result.isSuccess(), "嵌套 play_url 应解析成功");
        assertEquals("https://cdn/b.mp4", result.getPlayAddresses().get(0)
                .getVideoPlayAddressChannels().get(0).getVideoPlayAddressUrl());
    }

    /**
     * supports 覆盖 json 家族。
     */
    @Test
    void supportsJsonFamily() {
        JsonApiVipParser parser = new JsonApiVipParser();

        assertTrue(parser.supports("json"), "json 应支持");
        assertTrue(parser.supports("json-api"), "json-api 应支持");
        assertTrue(parser.supports("generic"), "generic 应支持");
        assertFalse(parser.supports("direct"), "direct 不应支持");
    }

    /**
     * 空白 URL 返回错误且不触网。
     */
    @Test
    void blankUrlReturnsError() {
        JsonApiVipParser parser = new JsonApiVipParser();

        VipParseResult blank = parser.parse(new VipParseRequest("  ", "json"));
        assertFalse(blank.isSuccess(), "空白 URL 应返回错误");
        assertEquals("URL 为空", blank.getErrorMessage());

        VipParseResult nullUrl = parser.parse(new VipParseRequest(null, "json"));
        assertFalse(nullUrl.isSuccess(), "null URL 应返回错误");
    }

    /**
     * 反射调用私有 parseJsonResponse(JsonNode, String)。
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
