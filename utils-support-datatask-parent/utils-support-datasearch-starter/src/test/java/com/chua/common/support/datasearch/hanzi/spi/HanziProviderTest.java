package com.chua.common.support.datasearch.hanzi.spi;

import com.chua.common.support.datasearch.hanzi.spi.impl.OnlineHanziProvider;

import com.chua.common.support.datasearch.hanzi.model.HanziInfo;
import com.chua.common.support.datasearch.hanzi.spi.HanziProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnlineHanziProvider} 单元测试：名称、SPI 注册、解析映射、
 * 空参守卫、注入索引下的精确查询 / 搜索 / 随机、兜底数据与私有助手口径。
 *
 * <p>离线口径：通过反射注入内存索引（{@code index}）或调用离线纯函数，
 * 不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class HanziProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 空参查询返回空。
     */
    @Test
    void getBlankCharacterReturnsNull() {
        OnlineHanziProvider provider = new OnlineHanziProvider();

        assertNull(provider.get(null), "null 汉字应返回空");
        assertNull(provider.get(""), "空串汉字应返回空");
        assertNull(provider.get("   "), "空白汉字应返回空");
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsChineseXinhua() {
        assertEquals("chinese-xinhua", new OnlineHanziProvider().name());
    }

    /**
     * parse：缺失字段产出空串（不抛异常、不产出 null）。
     */
    @Test
    void parseMissingKeysYieldEmptyStrings() throws Exception {
        HanziInfo info = invokeParse(MAPPER.readTree("{}"));

        assertNotNull(info, "空对象节点仍应产出词条");
        assertEquals("", info.getCharacter());
        assertEquals("", info.getPinyin());
        assertEquals("", info.getRadicals());
        assertEquals("", info.getStrokes());
        assertEquals("", info.getExplanation());
        assertEquals("", info.getMore());
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(HanziProvider.class).getExtensions()
                        .contains("CHINESE-XINHUA"),
                "getExtensions 应返回大写注册名集合");
        HanziProvider provider = ServiceProvider.of(HanziProvider.class)
                .getExtension("chinese-xinhua");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OnlineHanziProvider.class, provider);
    }

    /**
     * parse：null 或非对象节点返回空。
     */
    @Test
    void parseNullOrNonObjectReturnsNull() throws Exception {
        assertNull(invokeParse(null), "null 节点应返回空");
        assertNull(invokeParse(MAPPER.readTree("[1,2]")), "数组节点应返回空");
    }

    /**
     * search：负数 limit 不截断，返回全部匹配。
     */
    @Test
    void searchNegativeLimitDoesNotTruncate() {
        OnlineHanziProvider provider = new OnlineHanziProvider();
        injectIndex(provider, Map.of(
                "中", hanzi("中", "zhōng"),
                "忠", hanzi("忠", "zhōng"),
                "钟", hanzi("钟", "zhōng")));

        List<HanziInfo> result = provider.search("zhōng", -1);

        assertEquals(3, result.size(), "负数 limit 应返回全部匹配，不截断");
    }

    /**
     * 内置兜底数据存在且词条完整。
     */
    @Test
    void fallbackDataPresent() throws Exception {
        Field field = OnlineHanziProvider.class.getDeclaredField("FALLBACK");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<HanziInfo> fallback = (List<HanziInfo>) field.get(null);

        assertNotNull(fallback, "内置兜底数据应存在");
        assertEquals(10, fallback.size(), "内置兜底数据应含 10 个常见汉字");
        assertTrue(fallback.stream().allMatch(info -> info.getCharacter() != null
                && !info.getCharacter().isBlank()), "兜底词条字符应完整");
    }

    /**
     * text 助手：缺失键产出空串，存在键取原值。
     */
    @Test
    void textMissingKeyReturnsEmptyString() throws Exception {
        JsonNode node = MAPPER.readTree("{\"word\":\"中\"}");

        assertEquals("", invokeText(node, "missing"), "缺失键应产出空串");
        assertEquals("中", invokeText(node, "word"), "存在键应取原值");
    }

    /**
     * 注入索引后精确查询命中 / 未命中。
     */
    @Test
    void getWithInjectedIndex() {
        OnlineHanziProvider provider = new OnlineHanziProvider();
        HanziInfo zhong = hanzi("中", "zhōng");
        injectIndex(provider, Map.of("中", zhong));

        assertEquals(zhong, provider.get("中"), "注入索引应命中");
        assertNull(provider.get("未"), "索引中不存在的字应返回空");
    }

    /**
     * parse：JSON 节点字段完整映射到汉字信息。
     */
    @Test
    void parseMapsJsonNodeToHanziInfo() throws Exception {
        JsonNode node = MAPPER.readTree(
                "{\"word\":\"中\",\"pinyin\":\"zhōng\",\"radicals\":\"丨\",\"strokes\":\"4\","
                        + "\"explanation\":\"中心\",\"more\":\"中间\"}");

        HanziInfo info = invokeParse(node);

        assertNotNull(info);
        assertEquals("中", info.getCharacter());
        assertEquals("zhōng", info.getPinyin());
        assertEquals("丨", info.getRadicals());
        assertEquals("4", info.getStrokes());
        assertEquals("中心", info.getExplanation());
        assertEquals("中间", info.getMore());
    }

    /**
     * search：空白关键词返回空列表，不触发加载。
     */
    @Test
    void searchBlankKeywordReturnsEmptyList() {
        OnlineHanziProvider provider = new OnlineHanziProvider();

        assertTrue(provider.search(null, 10).isEmpty(), "null 关键词应返回空列表");
        assertTrue(provider.search("   ", 10).isEmpty(), "空白关键词应返回空列表");
    }

    /**
     * 注入索引后按关键词搜索命中。
     */
    @Test
    void searchWithInjectedIndex() {
        OnlineHanziProvider provider = new OnlineHanziProvider();
        injectIndex(provider, Map.of("水", hanzi("水", "shuǐ", "水", "4", "河流、水面")));

        List<HanziInfo> result = provider.search("水", 10);

        assertEquals(1, result.size(), "部首命中应返回对应词条");
        assertEquals("水", result.get(0).getCharacter());
    }

    /**
     * 注入索引后随机返回索引内的词条。
     */
    @Test
    void randomWithInjectedIndex() {
        OnlineHanziProvider provider = new OnlineHanziProvider();
        HanziInfo one = hanzi("中", "zhōng");
        HanziInfo two = hanzi("华", "huá");
        injectIndex(provider, Map.of("中", one, "华", two));

        HanziInfo picked = provider.random();

        assertNotNull(picked, "索引非空时随机不应返回空");
        assertTrue(picked == one || picked == two, "随机结果应落在索引词条内");
    }

    /**
     * 反射调用私有静态 parse(JsonNode)。
     */
    private static HanziInfo invokeParse(JsonNode node) throws Exception {
        Method method = OnlineHanziProvider.class.getDeclaredMethod("parse", JsonNode.class);
        method.setAccessible(true);
        return (HanziInfo) method.invoke(null, node);
    }

    /**
     * 反射调用私有静态 text(JsonNode, String)。
     */
    private static String invokeText(JsonNode node, String key) throws Exception {
        Method method = OnlineHanziProvider.class.getDeclaredMethod("text",
                JsonNode.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, node, key);
    }

    /**
     * 通过反射注入内存索引，避免查询触发在线加载。
     *
     * @param provider 目标实现
     * @param index    字符 -> 汉字信息
     */
    private static void injectIndex(OnlineHanziProvider provider, Map<String, HanziInfo> index) {
        try {
            Field field = OnlineHanziProvider.class.getDeclaredField("index");
            field.setAccessible(true);
            field.set(provider, index);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("注入索引失败", e);
        }
    }

    /**
     * 构造测试用汉字信息。
     *
     * @param character 汉字
     * @param pinyin    拼音
     * @return 汉字信息
     */
    private static HanziInfo hanzi(String character, String pinyin) {
        return hanzi(character, pinyin, character, "4", "释义");
    }

    /**
     * 构造测试用汉字信息。
     *
     * @param character   汉字
     * @param pinyin      拼音
     * @param radicals    部首
     * @param strokes     笔画
     * @param explanation 释义
     * @return 汉字信息
     */
    private static HanziInfo hanzi(String character, String pinyin, String radicals,
                                   String strokes, String explanation) {
        return new HanziInfo(character, pinyin, radicals, strokes, explanation, "更多");
    }
}
