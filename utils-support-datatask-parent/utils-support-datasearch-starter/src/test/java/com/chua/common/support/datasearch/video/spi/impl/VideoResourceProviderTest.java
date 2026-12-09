package com.chua.common.support.datasearch.video.spi.impl;

import com.chua.common.support.datasearch.network.lang.code.ReturnPageResult;
import com.chua.common.support.datasearch.video.model.VideoInfoResult;
import com.chua.common.support.datasearch.video.model.VideoSearch;
import com.chua.common.support.datasearch.video.spi.AbstractResourceProvider;
import com.chua.common.support.datasearch.video.spi.ResourceProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 视频资源提供者测试：SPI 注册集合、磁力规范化、URL 模板替换、
 * 日期解析与离线（不触网）的错误/空结果契约。
 *
 * <p>离线口径：只调用带关键词守卫或未配置站点时提前返回的路径，不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class VideoResourceProviderTest {

    /**
     * 索引中的 21 个注册名（大写）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "BILIBILI", "DOUBAN", "DOUBAN2", "DUANJUW", "IKANTV", "MACCMS",
            "MUOU", "QUARK", "QUARKTV", "WANOU", "WUJI", "BTMULU", "DMHY",
            "NYAA", "TORRENTKITTY", "APIBAY", "MIKAN", "LIMETORRENTS",
            "ZHONGZISO", "RUTOR", "HTML-MAGNET");

    /**
     * 磁力规范化：缺 dn 时补真实标题；dn 为域名占位时替换；已有名字保持原样。
     */
    @Test
    void normalizeMagnetRules() {
        String noDn = "magnet:?xt=urn:btih:abcdef";
        assertEquals(noDn + "&dn=%E6%A0%87%E9%A2%98",
                ConfigurableMagnetResourceProvider.normalizeMagnet(noDn, "标题"),
                "缺 dn 时应补标题");

        String domainDn = "magnet:?xt=urn:btih:abcdef&dn=example.com";
        assertEquals("magnet:?xt=urn:btih:abcdef&dn=%E6%A0%87%E9%A2%98",
                ConfigurableMagnetResourceProvider.normalizeMagnet(domainDn, "标题"),
                "dn 为域名占位时应替换为标题");

        String realDn = "magnet:?xt=urn:btih:abcdef&dn=real-name";
        assertEquals(realDn, ConfigurableMagnetResourceProvider.normalizeMagnet(realDn, "标题"),
                "已有有意义 dn 时应保持原样");

        assertEquals("", ConfigurableMagnetResourceProvider.normalizeMagnet("", "标题"),
                "空磁力应原样返回");
    }

    /**
     * 可配置磁力源：未配置站点时返回空页；配置了站点但缺条目选择器时返回错误。
     */
    @Test
    void configurableMagnetNullSearchTolerated() {
        ConfigurableMagnetResourceProvider provider = new ConfigurableMagnetResourceProvider();

        VideoSearch blank = new VideoSearch("   ");
        ReturnPageResult<VideoInfoResult> blankResult = provider.searchResource(blank);
        assertFalse(blankResult.isSuccess(), "空白关键词应返回错误");
        assertEquals("关键词不能为空", blankResult.getMessage());

        VideoSearch keywordOnly = new VideoSearch("测试");
        ReturnPageResult<VideoInfoResult> emptyResult = provider.searchResource(keywordOnly);
        assertTrue(emptyResult.isSuccess(), "未配置站点应返回成功空页而非报错");
        assertTrue(emptyResult.getData() == null || emptyResult.getData().getData() == null
                || emptyResult.getData().getData().isEmpty(), "未配置站点结果应为空");
    }

    /**
     * 空白关键词在带守卫的实现上返回错误且不触网。
     */
    @Test
    void blankKeywordReturnsErrorWithoutNetwork() {
        ReturnPageResult<VideoInfoResult> result = new ConfigurableMagnetResourceProvider()
                .searchResource(new VideoSearch(""));

        assertFalse(result.isSuccess(), "空白关键词应返回错误结果");
        assertNotNull(result.getMessage(), "错误结果应带提示");
    }

    /**
     * 每个注册名都能经 getExtension 解析，且均为 AbstractResourceProvider 子类。
     */
    @Test
    void eachNameResolvesThroughGetExtension() {
        for (String name : EXPECTED) {
            ResourceProvider provider = ServiceProvider.of(ResourceProvider.class).getExtension(name);
            assertNotNull(provider, "扩展名应可解析: " + name);
            assertInstanceOf(AbstractResourceProvider.class, provider,
                    "实现应继承 AbstractResourceProvider: " + name);
        }
    }

    /**
     * 无极源：null 关键词被内部 catch 兜底成错误结果，不向外抛 NPE。
     */
    @Test
    void wuJiNullKeywordReturnsErrorWithoutNetwork() {
        WuJiResourceProvider provider = new WuJiResourceProvider();

        ReturnPageResult<VideoInfoResult> result = provider.searchResource(new VideoSearch());

        assertNotNull(result, "不应返回 null");
        assertFalse(result.isSuccess(), "null 关键词应兜底为错误结果");
    }

    /**
     * 声明 name() 的实现，其返回值与注册名一致。
     */
    @Test
    void declaredNameMethodMatchesRegistration() {
        assertEquals("html-magnet", new ConfigurableMagnetResourceProvider().name(),
                "可配置磁力源 name() 应为 html-magnet");
    }

    /**
     * 日期解析：多种日期与日期时间格式，非法输入返回空。
     */
    @Test
    void parseDateFormats() {
        assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5),
                ConfigurableMagnetResourceProvider.parseDate("2026-01-02 03:04:05"),
                "yyyy-MM-dd HH:mm:ss 应可解析");
        assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4),
                ConfigurableMagnetResourceProvider.parseDate("2026-01-02 03:04"),
                "yyyy-MM-dd HH:mm 应可解析");
        assertEquals(LocalDateTime.of(2026, 1, 2, 0, 0),
                ConfigurableMagnetResourceProvider.parseDate("2026/01/02"),
                "yyyy/MM/dd 应可解析");
        assertEquals(LocalDateTime.of(2026, 1, 2, 0, 0),
                ConfigurableMagnetResourceProvider.parseDate("2026.01.02"),
                "yyyy.MM.dd 应可解析");
        assertNull(ConfigurableMagnetResourceProvider.parseDate("not-a-date"), "非法日期应返回空");
        assertNull(ConfigurableMagnetResourceProvider.parseDate(""), "空日期应返回空");
    }

    /**
     * 配置了站点但缺条目选择器时返回错误提示。
     */
    @Test
    void configurableMagnetMissingItemSelectorReported() {
        com.chua.common.support.datasearch.video.model.VideoSource source =
                new com.chua.common.support.datasearch.video.model.VideoSource();
        source.setVideoSourceUrl("https://example.com/search?q={kw}");
        ConfigurableMagnetResourceProvider provider = new ConfigurableMagnetResourceProvider(source);

        ReturnPageResult<VideoInfoResult> result = provider.searchResource(new VideoSearch("测试"));

        assertFalse(result.isSuccess(), "缺条目选择器应返回错误");
        assertTrue(result.getMessage().contains("条目选择器"), "错误信息应指出缺条目选择器");
    }

    /**
     * 固定 HTML 离线解析：标题、磁力、大小与日期映射到结果字段。
     */
    @Test
    void configurableMagnetParsePageOffline() {
        String html = "<table><tbody>"
                + "<tr class=\"item\"><td><a href=\"/detail/1\">示例资源 A</a></td>"
                + "<td><a href=\"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\">磁力</a></td>"
                + "<td>1.2 GB</td><td>2026-01-02</td></tr>"
                + "</tbody></table>";
        ConfigurableMagnetResourceProvider.ScrapeConfig config =
                newConfig("https://example.com/search?q={kw}", "tr.item", "td:nth-child(1) a",
                        "td:nth-child(3)", "td:nth-child(4)");

        List<VideoInfoResult> results =
                new ConfigurableMagnetResourceProvider().parsePage(html, "https://example.com/", 10, config);

        assertEquals(1, results.size(), "应解析出 1 条结果");
        VideoInfoResult info = results.get(0);
        assertEquals("示例资源 A", info.getVideoName());
        assertEquals("0123456789abcdef0123456789abcdef01234567", info.getVideoOriginId());
        assertEquals("1.2 GB", info.getVideoSize());
        assertEquals(LocalDateTime.of(2026, 1, 2, 0, 0), info.getVideoPublishDate());
        assertTrue(info.getVideoUrl().startsWith("magnet:?xt=urn:btih:"), "播放地址应为磁力");
    }

    /**
     * URL 模板替换：{kw} 编码、{page} 与 {pageIndex} 互不干扰。
     */
    @Test
    void buildUrlReplacesPlaceholders() {
        assertEquals("https://x/search?q=a%20b&p=3&i=2",
                ConfigurableMagnetResourceProvider.buildUrl(
                        "https://x/search?q={kw}&p={page}&i={pageIndex}", "a b", 3),
                "占位符应按约定替换（pageIndex 先替换）");
        assertEquals("https://x/search?q=kw&p=1&i=0",
                ConfigurableMagnetResourceProvider.buildUrl(
                        "https://x/search?q={keyword}&p={page}&i={pageIndex}", "kw", 0),
                "页码下限应归一为 1，pageIndex 下限为 0");
    }

    /**
     * SPI 注册集合恰为索引中的 21 个大写注册名。
     */
    @Test
    void spiRegistrationMatchesServiceIndex() {
        Set<String> names = ServiceProvider.of(ResourceProvider.class).getExtensions();

        assertEquals(EXPECTED, names, "注册名集合应与索引一致");
        assertEquals(21, names.size(), "应注册 21 个资源提供者");
    }

    /**
     * 构造抓取配置（包级可见构造器）。
     *
     * @param url    搜索地址模板
     * @param item   条目选择器
     * @param title  标题选择器
     * @param size   大小选择器
     * @param date   日期选择器
     * @return 抓取配置
     */
    private static ConfigurableMagnetResourceProvider.ScrapeConfig newConfig(
            String url, String item, String title, String size, String date) {
        try {
            var ctor = ConfigurableMagnetResourceProvider.ScrapeConfig.class.getDeclaredConstructor(
                    String.class, String.class, String.class, String.class, String.class,
                    String.class, String.class, String.class, Integer.class);
            ctor.setAccessible(true);
            return ctor.newInstance("test-site", url, item, title, null, null, size, date, null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("构造抓取配置失败", e);
        }
    }
}
