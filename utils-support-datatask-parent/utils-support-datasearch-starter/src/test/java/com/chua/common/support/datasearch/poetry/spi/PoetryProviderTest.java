package com.chua.common.support.datasearch.poetry.spi;

import com.chua.common.support.datasearch.poetry.spi.impl.OnlinePoetryProvider;

import com.chua.common.support.datasearch.poetry.model.PoetryInfo;
import com.chua.common.support.datasearch.poetry.spi.PoetryProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnlinePoetryProvider} 单元测试：名称、SPI 注册、解析映射、
 * 空参守卫与注入内置兜底语料后的检索 / 随机。
 *
 * <p>离线口径：通过反射注入内存语料缓存（{@code cached}）或调用离线纯函数，
 * 不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PoetryProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsChinesePoetry() {
        assertEquals("chinese-poetry", new OnlinePoetryProvider().name());
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(PoetryProvider.class).getExtensions()
                        .contains("CHINESE-POETRY"),
                "getExtensions 应返回大写注册名集合");
        PoetryProvider provider = ServiceProvider.of(PoetryProvider.class)
                .getExtension("chinese-poetry");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OnlinePoetryProvider.class, provider);
    }

    /**
     * 空白关键词 / 空白作者返回空列表，不触发加载。
     */
    @Test
    void blankKeywordReturnsEmpty() {
        OnlinePoetryProvider provider = new OnlinePoetryProvider();

        assertTrue(provider.search(null, 10).isEmpty(), "null 关键词应返回空列表");
        assertTrue(provider.search("   ", 10).isEmpty(), "空白关键词应返回空列表");
        assertTrue(provider.byAuthor(null, 10).isEmpty(), "null 作者应返回空列表");
        assertTrue(provider.byAuthor("  ", 10).isEmpty(), "空白作者应返回空列表");
    }

    /**
     * parse：JSON 节点字段映射，标题 / 作者缺失或非法节点返回空。
     */
    @Test
    void parseJsonNode() throws Exception {
        JsonNode node = MAPPER.readTree(
                "{\"title\":\"静夜思\",\"author\":\"李白\",\"paragraphs\":[\"床前明月光\","
                        + "\"疑是地上霜\"]}");

        PoetryInfo info = invokeParse(node);

        assertNotNull(info);
        assertEquals("静夜思", info.getTitle());
        assertEquals("李白", info.getAuthor());
        assertEquals("唐代", info.getDynasty(), "语料应归属唐代");
        assertEquals(2, info.getParagraphs().size());
        assertEquals("床前明月光", info.getParagraphs().get(0));

        assertNull(invokeParse(MAPPER.readTree("{\"title\":\"\"}")), "标题缺失应返回空");
        assertNull(invokeParse(null), "null 节点应返回空");
        assertNull(invokeParse(MAPPER.readTree("[1]")), "数组节点应返回空");
    }

    /**
     * 注入内置兜底语料后的作者检索、关键词搜索与随机。
     */
    @Test
    void queryWithInjectedFallbackCorpus() throws Exception {
        OnlinePoetryProvider provider = new OnlinePoetryProvider();
        Field fallbackField = OnlinePoetryProvider.class.getDeclaredField("FALLBACK");
        fallbackField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<PoetryInfo> fallback = (List<PoetryInfo>) fallbackField.get(null);
        Field cachedField = OnlinePoetryProvider.class.getDeclaredField("cached");
        cachedField.setAccessible(true);
        cachedField.set(provider, fallback);

        List<PoetryInfo> byLiBai = provider.byAuthor("李白", 10);
        assertEquals(2, byLiBai.size(), "兜底语料中李白应占 2 篇");

        List<PoetryInfo> matched = provider.search("明月", 10);
        assertEquals(1, matched.size(), "按正文关键词应命中 1 篇");
        assertEquals("静夜思", matched.get(0).getTitle());

        PoetryInfo random = provider.random();
        assertNotNull(random, "语料非空时随机不应返回空");
        assertTrue(fallback.contains(random), "随机结果应落在兜底语料内");
    }

    /**
     * 反射调用私有静态 parse(JsonNode)。
     */
    private static PoetryInfo invokeParse(JsonNode node) throws Exception {
        Method method = OnlinePoetryProvider.class.getDeclaredMethod("parse", JsonNode.class);
        method.setAccessible(true);
        return (PoetryInfo) method.invoke(null, node);
    }
}
