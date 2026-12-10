package com.chua.common.support.datasearch.video.spi;

import com.chua.common.support.datasearch.video.spi.impl.DemoSubtitleSearchProvider;

import com.chua.common.support.datasearch.network.lang.code.ReturnPageResult;
import com.chua.common.support.datasearch.video.model.SubtitleSearchRequest;
import com.chua.common.support.datasearch.video.model.SubtitleSearchResult;
import com.chua.common.support.datasearch.video.spi.SubtitleSearchProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DemoSubtitleSearchProvider} 单元测试：名称、SPI 注册、
 * 空关键词守卫与 HTML 降级解析。
 *
 * <p>离线口径：HTML 降级解析为私有纯函数，经反射断言；不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SubtitleSearchProviderTest {

    /**
     * SPI 注册：索引中唯一实现，扩展名集合含大写注册名。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(SubtitleSearchProvider.class).getExtensions()
                        .contains("SUBHD"),
                "getExtensions 应返回大写注册名集合");
        SubtitleSearchProvider provider =
                ServiceProvider.of(SubtitleSearchProvider.class).getExtension("subhd");
        assertNotNull(provider, "小写扩展名应能解析");
        assertTrue(provider instanceof DemoSubtitleSearchProvider, "应解析到 subhd 实现");
    }

    /**
     * 空关键词返回错误，不触网。
     */
    @Test
    void blankKeywordReturnsError() {
        DemoSubtitleSearchProvider provider = new DemoSubtitleSearchProvider();

        ReturnPageResult<SubtitleSearchResult> blank =
                provider.searchSubtitles(SubtitleSearchRequest.builder().keyword("").build());
        assertFalse(blank.isSuccess(), "空关键词应返回错误");
        assertEquals("关键词不能为空", blank.getMessage());

        ReturnPageResult<SubtitleSearchResult> nullKeyword =
                provider.searchSubtitles(SubtitleSearchRequest.builder().keyword(null).build());
        assertFalse(nullKeyword.isSuccess(), "null 关键词应返回错误");
    }

    /**
     * HTML 降级解析：结果区域内的字幕卡片被解析为条目。
     */
    @Test
    void parseHtmlFallbackOffline() throws Exception {
        String html = "<html><body><div>侧栏推荐</div>"
                + "<h2>盗梦空间 的搜索结果</h2>"
                + "<a href=\"/d/abc123\">详情</a>"
                + "<a href=\"/a/xyz789\">中英双语 SRT</a>"
                + "</body></html>";
        SubtitleSearchRequest request = SubtitleSearchRequest.builder()
                .keyword("盗梦空间").page(1).pageSize(10).build();

        Method method = DemoSubtitleSearchProvider.class.getDeclaredMethod("parseHtmlFallback",
                String.class, String.class, SubtitleSearchRequest.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        ReturnPageResult<SubtitleSearchResult> result =
                (ReturnPageResult<SubtitleSearchResult>) method.invoke(
                        new DemoSubtitleSearchProvider(), html, "盗梦空间", request);

        assertTrue(result.isSuccess(), "HTML 降级解析应成功");
        List<SubtitleSearchResult> items = result.getData().getData();
        assertEquals(1, items.size(), "应解析出 1 条字幕");
        SubtitleSearchResult item = items.get(0);
        assertEquals("盗梦空间", item.getVideoName(), "视频名应回填关键词");
        assertEquals("https://subhd.tv/d/abc123", item.getVideoUrl(), "详情链接应补全域名");
        assertTrue(item.getSubtitleId().startsWith("subhd-"), "字幕标识应带 subhd- 前缀");
        assertEquals("subhd", item.getSource());
    }
}
