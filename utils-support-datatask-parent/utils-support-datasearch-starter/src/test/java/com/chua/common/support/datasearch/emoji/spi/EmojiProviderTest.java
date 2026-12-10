package com.chua.common.support.datasearch.emoji.spi;

import com.chua.common.support.datasearch.emoji.spi.impl.MemecubEmojiProvider;

import com.chua.common.support.datasearch.emoji.model.EmojiInfo;
import com.chua.common.support.datasearch.emoji.spi.EmojiProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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
        assertTrue(ServiceProvider.of(EmojiProvider.class).getExtensions()
                        .contains("MEMECUB"),
                "getExtensions 应返回大写注册名集合");
        EmojiProvider provider = ServiceProvider.of(EmojiProvider.class).getExtension("memecub");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(MemecubEmojiProvider.class, provider);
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
}
