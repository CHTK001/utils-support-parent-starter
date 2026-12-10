package com.chua.common.support.datasearch.idiom.spi;

import com.chua.common.support.datasearch.idiom.spi.impl.OnlineIdiomProvider;

import com.chua.common.support.datasearch.idiom.model.IdiomInfo;
import com.chua.common.support.datasearch.idiom.spi.IdiomProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnlineIdiomProvider} 单元测试：名称、SPI 注册、解析映射、
 * 空参守卫、首字索引 / 接龙与注入索引下的查询。
 *
 * <p>离线口径：通过反射注入内存索引（{@code index}）或调用离线纯函数，
 * 不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class IdiomProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsChineseXinhua() {
        assertEquals("chinese-xinhua", new OnlineIdiomProvider().name());
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(IdiomProvider.class).getExtensions()
                        .contains("CHINESE-XINHUA"),
                "getExtensions 应返回大写注册名集合");
        IdiomProvider provider = ServiceProvider.of(IdiomProvider.class)
                .getExtension("chinese-xinhua");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OnlineIdiomProvider.class, provider);
    }

    /**
     * 首字索引驱动接龙：成语取末字匹配，单字直接匹配。
     */
    @Test
    void firstCharIndexAndChain() {
        OnlineIdiomProvider provider = new OnlineIdiomProvider();
        injectIndex(provider, Map.of(
                "守株待兔", idiom("守株待兔"),
                "兔死狐悲", idiom("兔死狐悲")));

        List<IdiomInfo> byChain = provider.chain("守株待兔", 10);
        assertEquals(1, byChain.size(), "应接龙到以末字开头的成语");
        assertEquals("兔死狐悲", byChain.get(0).getWord());

        List<IdiomInfo> byFirstChar = provider.findByFirstChar("守", 10);
        assertEquals(1, byFirstChar.size());
        assertEquals("守株待兔", byFirstChar.get(0).getWord());

        List<IdiomInfo> bySingleChar = provider.chain("兔", 10);
        assertEquals(1, bySingleChar.size(), "单字起点应直接作为首字匹配");
        assertEquals("兔死狐悲", bySingleChar.get(0).getWord());
    }

    /**
     * 空白关键词 / 空白起点返回空列表，不触发加载。
     */
    @Test
    void blankKeywordReturnsEmpty() {
        OnlineIdiomProvider provider = new OnlineIdiomProvider();

        assertTrue(provider.search(null, 10).isEmpty(), "null 关键词应返回空列表");
        assertTrue(provider.search("   ", 10).isEmpty(), "空白关键词应返回空列表");
        assertTrue(provider.chain(null, 10).isEmpty(), "null 接龙起点应返回空列表");
        assertTrue(provider.findByFirstChar("", 10).isEmpty(), "空首字应返回空列表");
    }

    /**
     * 空词查询返回空。
     */
    @Test
    void getBlankWordReturnsNull() {
        OnlineIdiomProvider provider = new OnlineIdiomProvider();

        assertNull(provider.get(null), "null 词应返回空");
        assertNull(provider.get("   "), "空白词应返回空");
    }

    /**
     * parse：JSON 节点字段完整映射，非法节点返回空。
     */
    @Test
    void parseJsonNode() throws Exception {
        JsonNode node = MAPPER.readTree(
                "{\"word\":\"守株待兔\",\"pinyin\":\"shǒu zhū dài tù\",\"abbreviation\":\"szdt\","
                        + "\"derivation\":\"《韩非子》\",\"explanation\":\"比喻不主动努力\","
                        + "\"example\":\"学习不能守株待兔\"}");

        IdiomInfo info = invokeParse(node);

        assertNotNull(info);
        assertEquals("守株待兔", info.getWord());
        assertEquals("shǒu zhū dài tù", info.getPinyin());
        assertEquals("szdt", info.getAbbreviation());
        assertEquals("《韩非子》", info.getDerivation());
        assertEquals("比喻不主动努力", info.getExplanation());
        assertEquals("学习不能守株待兔", info.getExample());

        assertNull(invokeParse(null), "null 节点应返回空");
        assertNull(invokeParse(MAPPER.readTree("[1]")), "数组节点应返回空");
    }

    /**
     * 注入内置兜底索引后的精确查询与搜索。
     */
    @Test
    void queryWithInjectedFallbackIndex() throws Exception {
        OnlineIdiomProvider provider = new OnlineIdiomProvider();
        Field fallbackField = OnlineIdiomProvider.class.getDeclaredField("FALLBACK");
        fallbackField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<IdiomInfo> fallback = (List<IdiomInfo>) fallbackField.get(null);
        Map<String, IdiomInfo> index = new LinkedHashMap<>();
        for (IdiomInfo info : fallback) {
            index.put(info.getWord(), info);
        }
        injectIndex(provider, index);

        IdiomInfo found = provider.get("守株待兔");
        assertNotNull(found, "兜底索引中应能查到词条");
        assertEquals("守株待兔", found.getWord());
        assertNull(provider.get("不存在的成语"), "索引中不存在的词应返回空");

        List<IdiomInfo> matched = provider.search("守株", 10);
        assertEquals(1, matched.size(), "按词形关键词应命中 1 条");
    }

    /**
     * 反射调用私有静态 parse(JsonNode)。
     */
    private static IdiomInfo invokeParse(JsonNode node) throws Exception {
        Method method = OnlineIdiomProvider.class.getDeclaredMethod("parse", JsonNode.class);
        method.setAccessible(true);
        return (IdiomInfo) method.invoke(null, node);
    }

    /**
     * 通过反射注入内存索引，避免查询触发在线加载。
     *
     * @param provider 目标实现
     * @param index    词形 -> 成语信息
     */
    private static void injectIndex(OnlineIdiomProvider provider, Map<String, IdiomInfo> index) {
        try {
            Field field = OnlineIdiomProvider.class.getDeclaredField("index");
            field.setAccessible(true);
            field.set(provider, index);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("注入索引失败", e);
        }
    }

    /**
     * 构造测试用成语信息。
     *
     * @param word 词形
     * @return 成语信息
     */
    private static IdiomInfo idiom(String word) {
        return new IdiomInfo(word, "pinyin", "abbr", "出处", "释义", "例句");
    }
}
