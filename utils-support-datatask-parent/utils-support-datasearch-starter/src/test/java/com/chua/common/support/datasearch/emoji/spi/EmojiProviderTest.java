package com.chua.common.support.datasearch.emoji.spi;

import com.chua.common.support.datasearch.emoji.spi.impl.BingEmojiProvider;
import com.chua.common.support.datasearch.emoji.spi.impl.DoutulaEmojiProvider;
import com.chua.common.support.datasearch.emoji.spi.impl.MemecubEmojiProvider;

import com.chua.common.support.datasearch.emoji.model.EmojiInfo;
import com.chua.common.support.datasearch.emoji.spi.EmojiProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MemecubEmojiProvider} 单元测试：名称、SPI 注册、条目解析
 * （字段映射、标签拼装、缩略图兜底、无效条目跳过）、API Key 解析口径
 * （系统属性优先、环境变量兜底）、URL 编码与空关键词守卫。
 *
 * <p>离线口径：全部经反射调用实现内的离线纯函数，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class EmojiProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 系统属性名：memecub API Key。
     */
    private static final String PROP_API_KEY = "memecub.api.key";

    /**
     * 环境变量名：memecub API Key。
     */
    private static final String ENV_API_KEY = "MEMECUB_API_KEY";

    @AfterEach
    void clearApiKeyProperty() {
        System.clearProperty(PROP_API_KEY);
    }

    /**
     * parseItem 映射全部字段并拼装标签（license 码、署名、可商用标记）。
     */
    @Test
    void parseItemMapsFieldsAndAssemblesTags() throws Exception {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();
        JsonNode node = MAPPER.readTree(
                "{\"id\":\"e1\",\"title\":\"狗子\",\"url\":\"https://img/e1.jpg\","
                        + "\"thumb_url\":\"https://img/e1_thumb.jpg\",\"page_url\":\"https://memecub.com/e1\","
                        + "\"license\":{\"code\":\"CC-BY\",\"commercial_use\":true},\"attribution\":\"原创\"}");

        EmojiInfo info = invokeParseItem(provider, node);

        assertNotNull(info, "有效条目应解析成功");
        assertEquals("e1", info.getId());
        assertEquals("狗子", info.getTitle());
        assertEquals("https://img/e1.jpg", info.getImageUrl());
        assertEquals("https://img/e1_thumb.jpg", info.getThumbUrl());
        assertEquals("https://memecub.com/e1", info.getDetailUrl());
        assertEquals("memecub", info.getSource());
        assertEquals(List.of("CC-BY", "原创", "可商用"), info.getTags(), "标签应按 license/署名/可商用拼装");
    }

    /**
     * text 助手：缺失 / 空 / 空白节点返回空，有效文本原样返回。
     */
    @Test
    void textHelperHandlesMissingAndPresentNodes() throws Exception {
        JsonNode object = MAPPER.readTree("{\"k\":\"v\",\"blank\":\"  \"}");

        assertNull(invokeText(object.path("missing")), "缺失节点应返回空");
        assertNull(invokeText(null), "null 节点应返回空");
        assertNull(invokeText(MAPPER.readTree("null")), "null 节点应返回空");
        assertEquals("v", invokeText(object.path("k")), "有效文本应原样返回");
        assertNull(invokeText(object.path("blank")), "空白文本应返回空");
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        var extensions = ServiceProvider.of(EmojiProvider.class).getExtensions();
        assertTrue(extensions.contains("MEMECUB"), "getExtensions 应返回大写注册名集合");
        assertTrue(extensions.contains("BING"), "bing 应已注册");
        assertTrue(extensions.contains("DOUTULA"), "doutula 应已注册");
        EmojiProvider provider = ServiceProvider.of(EmojiProvider.class).getExtension("memecub");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(MemecubEmojiProvider.class, provider);
        assertInstanceOf(DoutulaEmojiProvider.class,
                ServiceProvider.of(EmojiProvider.class).getExtension("doutula"),
                "doutula 扩展名应解析到实现");
    }

    /**
     * API Key：系统属性缺失或空白时回落环境变量，最终可为空串（走免费额度）。
     */
    @Test
    void resolveApiKeyFallsBackToEnvVar() throws Exception {
        System.clearProperty(PROP_API_KEY);
        String env = System.getenv(ENV_API_KEY);
        String expected = env == null ? "" : env.trim();

        assertEquals(expected, invokeResolveApiKey(),
                "系统属性缺失时应回落环境变量（未配置时为空串）");
    }

    /**
     * parseItem：缺少原图地址的条目返回空。
     */
    @Test
    void parseItemReturnsNullForMissingUrl() throws Exception {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();
        JsonNode node = MAPPER.readTree("{\"id\":\"e2\",\"title\":\"无图\"}");

        assertNull(invokeParseItem(provider, node), "缺原图地址应返回空");
    }

    /**
     * parseItem：缩略图缺失时兜底使用原图地址。
     */
    @Test
    void parseItemFallsBackImageUrlWhenThumbMissing() throws Exception {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();
        JsonNode node = MAPPER.readTree(
                "{\"id\":\"e3\",\"title\":\"无缩略图\",\"url\":\"https://img/e3.jpg\"}");

        EmojiInfo info = invokeParseItem(provider, node);

        assertNotNull(info);
        assertEquals("https://img/e3.jpg", info.getThumbUrl(), "缩略图缺失应兜底原图地址");
    }

    /**
     * API Key：系统属性优先于环境变量。
     */
    @Test
    void resolveApiKeyPrefersSystemProperty() throws Exception {
        System.setProperty(PROP_API_KEY, "sys-key");

        assertEquals("sys-key", invokeResolveApiKey(), "系统属性应优先返回");
    }

    /**
     * parseItems：数据数组中的无效条目被跳过，有效条目保留。
     */
    @Test
    void parseItemsSkipsInvalidEntries() throws Exception {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();
        String body = "{\"data\":[{\"id\":\"e1\",\"title\":\"a\",\"url\":\"https://img/e1.jpg\"},"
                + "{\"id\":\"e2\",\"title\":\"无图\"}],\"total\":2}";

        List<EmojiInfo> items = invokeParseItems(provider, body);

        assertEquals(1, items.size(), "无效条目应被跳过");
        assertEquals("e1", items.get(0).getId());
    }

    /**
     * EmojiInfo.toMap 包含全部字段。
     */
    @Test
    void emojiInfoToMapContainsAllFields() {
        EmojiInfo info = new EmojiInfo("e1", "标题", "img", "thumb", "detail", "memecub",
                List.of("标签"));
        Map<String, Object> map = info.toMap();

        assertEquals("e1", map.get("id"));
        assertEquals("标题", map.get("title"));
        assertEquals("img", map.get("imageUrl"));
        assertEquals("thumb", map.get("thumbUrl"));
        assertEquals("detail", map.get("detailUrl"));
        assertEquals("memecub", map.get("source"));
        assertEquals(List.of("标签"), map.get("tags"));
    }

    /**
     * 空白关键词（null / 空白串）返回空列表，不触发抓取。
     */
    @Test
    void blankKeywordReturnsEmptyList() {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();

        assertTrue(provider.search(null, 1).isEmpty(), "null 关键词应返回空列表");
        assertTrue(provider.search("   ", 1).isEmpty(), "空白关键词应返回空列表");
    }

    /**
     * 空串关键词返回空列表。
     */
    @Test
    void emptyKeywordReturnsEmptyList() {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();

        assertTrue(provider.search("", 1).isEmpty(), "空串关键词应返回空列表");
    }

    /**
     * parseItems：非法响应体（非 JSON / data 非数组）返回空列表。
     */
    @Test
    void parseItemsReturnsEmptyForInvalidBody() throws Exception {
        MemecubEmojiProvider provider = new MemecubEmojiProvider();

        assertTrue(invokeParseItems(provider, "not-json").isEmpty(), "非 JSON 应返回空列表");
        assertTrue(invokeParseItems(provider, "{\"data\":\"not-array\"}").isEmpty(),
                "data 非数组应返回空列表");
        assertTrue(invokeParseItems(provider, "{\"nodata\":1}").isEmpty(),
                "缺 data 应返回空列表");
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsMemecub() {
        assertEquals("memecub", new MemecubEmojiProvider().name());
    }

    /**
     * doutula：新版结构（src + 绝对详情链接 + alt 标题）能被解析。
     */
    @Test
    void doutulaParseItemMapsCurrentMarkup() throws Exception {
        DoutulaEmojiProvider provider = new DoutulaEmojiProvider();
        String html = "<div class=\"pic-content text-center\">"
                + "<a class=\"col-xs-6 col-md-2\" href=\"https://www.doutula.com/photo/3148044\">"
                + "<img referrerpolicy=\"no-referrer\" "
                + "src=\"https://img.doutupk.com/production/uploads/image/x.jpg\" "
                + "data-backup=\"https://img.doutupk.com/production/uploads/image/x.jpg\" "
                + "class=\"img-responsive image_dtb\" alt=\"狗子!狗子!\"/></a></div>";

        EmojiInfo info = invokeDoutulaParseItem(provider, doutulaItem(html));

        assertNotNull(info, "新版卡片应解析成功");
        assertEquals("3148044", info.getId(), "ID 应取自 /photo/ 后的数字");
        assertEquals("狗子!狗子!", info.getTitle(), "标题应取 img alt");
        assertEquals("https://img.doutupk.com/production/uploads/image/x.jpg", info.getImageUrl());
        assertEquals(info.getImageUrl(), info.getThumbUrl(), "该源无独立缩略图，两者同址");
        assertEquals("https://www.doutula.com/photo/3148044", info.getDetailUrl(),
                "绝对详情链接应原样保留");
        assertEquals("doutula", info.getSource());
    }

    /**
     * doutula：旧版结构（data-original + 相对链接 + 段落标题）仍兼容，链接补全站点前缀。
     */
    @Test
    void doutulaParseItemSupportsLegacyMarkup() throws Exception {
        DoutulaEmojiProvider provider = new DoutulaEmojiProvider();
        String html = "<div class=\"pic-content\">"
                + "<a href=\"/photo/123\"><img data-original=\"http://img.soutula.com/large/a.gif\"/>"
                + "<p style=\"display:none\">旧标题</p></a></div>";

        EmojiInfo info = invokeDoutulaParseItem(provider, doutulaItem(html));

        assertNotNull(info, "旧版卡片应解析成功");
        assertEquals("123", info.getId());
        assertEquals("旧标题", info.getTitle(), "缺 alt 时取段落标题");
        assertEquals("http://img.soutula.com/large/a.gif", info.getImageUrl(), "取 data-original");
        assertEquals("http://www.doutula.com/photo/123", info.getDetailUrl(), "相对链接应补全前缀");
    }

    /**
     * doutula：懒加载占位图不被当成表情返回。
     */
    @Test
    void doutulaParseItemSkipsLoaderPlaceholder() throws Exception {
        DoutulaEmojiProvider provider = new DoutulaEmojiProvider();
        String html = "<div class=\"pic-content\">"
                + "<a href=\"/photo/1\"><img src=\"/Public/lazyload/img/transparent.gif\"/></a></div>";

        assertNull(invokeDoutulaParseItem(provider, doutulaItem(html)), "占位图条目应返回空");
    }

    /**
     * doutula：空白关键词返回空列表，不触发抓取。
     */
    @Test
    void doutulaBlankKeywordReturnsEmptyList() {
        DoutulaEmojiProvider provider = new DoutulaEmojiProvider();

        assertTrue(provider.search(null, 1).isEmpty(), "null 关键词应返回空列表");
        assertTrue(provider.search("  ", 1).isEmpty(), "空白关键词应返回空列表");
        assertEquals("doutula", provider.name());
    }

    /**
     * bing：优先用 CDN 缩略图放大版作为原图，避免源站防盗链。
     */
    @Test
    void bingParseItemPrefersCdnLargeImage() throws Exception {
        BingEmojiProvider provider = new BingEmojiProvider();
        String html = "<a class=\"iusc\" m='{\"murl\":\"https://pic.nximg.cn/a.jpg\","
                + "\"turl\":\"https://ts4.mm.bing.net/th?id=OIP.X&pid=15.1\","
                + "\"purl\":\"https://www.nipic.com/show/1.html\",\"t\":\"狗 摄影图\"}'></a>";

        EmojiInfo info = invokeBingParseItem(provider, bingItem(html));

        assertNotNull(info, "有效结果项应解析成功");
        assertEquals("https://ts4.mm.bing.net/th?id=OIP.X&pid=15.1&w=1200&h=1200",
                info.getImageUrl(), "原图应取 CDN 放大版");
        assertEquals("https://ts4.mm.bing.net/th?id=OIP.X&pid=15.1", info.getThumbUrl());
        assertEquals("https://www.nipic.com/show/1.html", info.getDetailUrl());
        assertEquals("狗 摄影图", info.getTitle());
        assertEquals("bing", info.getSource());
    }

    /**
     * bing：缩略图不是 CDN 地址时回落源站原图；两者都缺失返回空。
     */
    @Test
    void bingParseItemFallsBackToOriginalUrl() throws Exception {
        BingEmojiProvider provider = new BingEmojiProvider();
        String nonCdn = "<a class=\"iusc\" m='{\"murl\":\"https://pic/a.jpg\","
                + "\"turl\":\"https://other/b.jpg\"}'></a>";

        assertEquals("https://pic/a.jpg",
                invokeBingParseItem(provider, bingItem(nonCdn)).getImageUrl(),
                "非 CDN 缩略图应回落源站原图");

        String noUrl = "<a class=\"iusc\" m='{\"t\":\"无地址\"}'></a>";
        assertNull(invokeBingParseItem(provider, bingItem(noUrl)), "无任何地址应返回空");
    }

    /**
     * encode：空格转 %20，特殊字符按 UTF-8 百分号编码。
     */
    @Test
    void encodeProducesCorrectUrlEncoding() throws Exception {
        assertEquals("hello%20world", invokeEncode("hello world"), "空格应转 %20");
        assertEquals("a%2Bb", invokeEncode("a+b"), "加号应转 %2B");
        assertEquals("%E4%B8%AD%E6%96%87", invokeEncode("中文"), "中文应按 UTF-8 编码");
    }

    /**
     * 反射调用私有 parseItem(JsonNode)。
     */
    private static EmojiInfo invokeParseItem(MemecubEmojiProvider provider, JsonNode node)
            throws Exception {
        Method method = MemecubEmojiProvider.class.getDeclaredMethod("parseItem", JsonNode.class);
        method.setAccessible(true);
        return (EmojiInfo) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 parseItems(String)。
     */
    private static List<EmojiInfo> invokeParseItems(MemecubEmojiProvider provider, String body)
            throws Exception {
        Method method = MemecubEmojiProvider.class.getDeclaredMethod("parseItems", String.class);
        method.setAccessible(true);
        return (List<EmojiInfo>) method.invoke(provider, body);
    }

    /**
     * 反射调用私有静态 resolveApiKey()。
     */
    private static String invokeResolveApiKey() throws Exception {
        Method method = MemecubEmojiProvider.class.getDeclaredMethod("resolveApiKey");
        method.setAccessible(true);
        return (String) method.invoke(null);
    }

    /**
     * 反射调用私有静态 text(JsonNode)。
     */
    private static String invokeText(JsonNode node) throws Exception {
        Method method = MemecubEmojiProvider.class.getDeclaredMethod("text", JsonNode.class);
        method.setAccessible(true);
        return (String) method.invoke(null, node);
    }

    /**
     * 反射调用私有静态 encode(String)。
     */
    private static String invokeEncode(String keyword) throws Exception {
        Method method = MemecubEmojiProvider.class.getDeclaredMethod("encode", String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, keyword);
    }

    /**
     * 从 HTML 片段取出「斗图啦」结果项。
     *
     * @param html HTML 片段
     * @return 条目元素
     */
    private static Element doutulaItem(String html) {
        return Jsoup.parse(html).selectFirst("div.pic-content a[href]");
    }

    /**
     * 从 HTML 片段取出 Bing 结果项。
     *
     * @param html HTML 片段
     * @return 条目元素
     */
    private static Element bingItem(String html) {
        return Jsoup.parse(html).selectFirst("a.iusc");
    }

    /**
     * 反射调用「斗图啦」私有 parseItem(Element)。
     */
    private static EmojiInfo invokeDoutulaParseItem(DoutulaEmojiProvider provider, Element item)
            throws Exception {
        Method method = DoutulaEmojiProvider.class.getDeclaredMethod("parseItem", Element.class);
        method.setAccessible(true);
        return (EmojiInfo) method.invoke(provider, item);
    }

    /**
     * 反射调用 Bing 私有 parseItem(Element)。
     */
    private static EmojiInfo invokeBingParseItem(BingEmojiProvider provider, Element item)
            throws Exception {
        Method method = BingEmojiProvider.class.getDeclaredMethod("parseItem", Element.class);
        method.setAccessible(true);
        return (EmojiInfo) method.invoke(provider, item);
    }
}
