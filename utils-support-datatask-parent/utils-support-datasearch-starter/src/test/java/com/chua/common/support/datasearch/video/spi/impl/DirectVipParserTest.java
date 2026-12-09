package com.chua.common.support.datasearch.video.spi.impl;

import com.chua.common.support.datasearch.video.model.VipParseRequest;
import com.chua.common.support.datasearch.video.model.VipParseResult;
import com.chua.common.support.datasearch.video.spi.VipParser;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DirectVipParser} 单元测试：名称、SPI 注册、supports 大小写口径、
 * 直链判定与空白 URL 守卫。
 *
 * <p>离线口径：直链解析不触网。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DirectVipParserTest {

    /**
     * 非直链 URL 返回错误。
     */
    @Test
    void nonDirectUrlReturnsError() {
        VipParseResult result = new DirectVipParser()
                .parse(new VipParseRequest("https://v.qq.com/x/cover/abc.html", "direct"));

        assertFalse(result.isSuccess(), "非直链应返回错误");
        assertTrue(result.getErrorMessage().startsWith("非直链格式"), "错误信息应指出非直链");
        assertTrue(result.getPlayAddresses().isEmpty(), "失败结果不应含播放地址");
    }

    /**
     * supports 默认实现大小写不敏感。
     */
    @Test
    void supportsMatchesNameCaseInsensitively() {
        DirectVipParser parser = new DirectVipParser();

        assertTrue(parser.supports("direct"), "小写应匹配");
        assertTrue(parser.supports("DIRECT"), "大写应匹配");
        assertTrue(parser.supports("Direct"), "混合大小写应匹配");
        assertFalse(parser.supports("json"), "其它来源不应匹配");
    }

    /**
     * SPI 注册：VipParser 索引含 2 个实现（direct / json）。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(VipParser.class).getExtensions();

        assertEquals(Set.of("DIRECT", "JSON"), names, "应注册 direct 与 json 两个解析器");
        assertNotNull(ServiceProvider.of(VipParser.class).getExtension("direct"));
        assertNotNull(ServiceProvider.of(VipParser.class).getExtension("json"));
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsDirect() {
        assertEquals("direct", new DirectVipParser().name());
    }

    /**
     * 直链 URL 解析成功并产出播放地址。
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
     * 空白 URL 返回错误。
     */
    @Test
    void blankUrlReturnsError() {
        DirectVipParser parser = new DirectVipParser();

        VipParseResult blank = parser.parse(new VipParseRequest("", "direct"));
        assertFalse(blank.isSuccess(), "空 URL 应返回错误");
        assertEquals("URL 为空", blank.getErrorMessage());

        VipParseResult nullUrl = parser.parse(new VipParseRequest(null, "direct"));
        assertFalse(nullUrl.isSuccess(), "null URL 应返回错误");
    }
}
