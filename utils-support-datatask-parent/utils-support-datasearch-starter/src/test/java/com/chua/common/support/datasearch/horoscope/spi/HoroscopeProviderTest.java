package com.chua.common.support.datasearch.horoscope.spi;

import com.chua.common.support.datasearch.horoscope.spi.impl.OnlineHoroscopeProvider;

import com.chua.common.support.datasearch.horoscope.spi.HoroscopeProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnlineHoroscopeProvider} 单元测试：名称、SPI 注册、周期归一化、
 * 数值指数提取、空参守卫与内置兜底库结构。
 *
 * <p>离线口径：全部经反射调用实现内的离线纯函数与静态数据，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class HoroscopeProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 周期别名归一化：week 系归 week，month 系归 month，其余归 today。
     */
    @Test
    void normalizeTypeAliases() throws Exception {
        assertEquals("week", invokeNormalizeType("week"), "week 应归一化为 week");
        assertEquals("week", invokeNormalizeType("weekly"), "weekly 应归一化为 week");
        assertEquals("week", invokeNormalizeType("week_love"), "week_love 应归一化为 week");
        assertEquals("month", invokeNormalizeType("month"), "month 应归一化为 month");
        assertEquals("month", invokeNormalizeType("monthly"), "monthly 应归一化为 month");
        assertEquals("today", invokeNormalizeType("today"), "today 应保持 today");
        assertEquals("today", invokeNormalizeType("day"), "day 应归一化为 today");
        assertEquals("today", invokeNormalizeType("  unknown  "), "未知类型应回落 today");
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsVvhan() {
        assertEquals("vvhan", new OnlineHoroscopeProvider().name());
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(HoroscopeProvider.class).getExtensions()
                        .contains("VVHAN"),
                "getExtensions 应返回大写注册名集合");
        HoroscopeProvider provider = ServiceProvider.of(HoroscopeProvider.class).getExtension("vvhan");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OnlineHoroscopeProvider.class, provider);
    }

    /**
     * 内置兜底库：十二星座齐全，每个星座含 today/week/month 三档。
     */
    @Test
    void fallbackLibrary() throws Exception {
        Field field = OnlineHoroscopeProvider.class.getDeclaredField("FALLBACK");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Map<String, ?>> fallback = (Map<String, Map<String, ?>>) field.get(null);

        assertNotNull(fallback, "内置兜底库应存在");
        assertEquals(12, fallback.size(), "应含十二星座");
        assertTrue(fallback.keySet().contains("白羊座"), "应含白羊座");
        Map<String, ?> inner = fallback.get("白羊座");
        assertNotNull(inner);
        assertEquals(3, inner.size(), "每星座应含 today/week/month 三档");
        assertTrue(inner.keySet().containsAll(Set.of("today", "week", "month")));
    }

    /**
     * num 数值指数提取：数字节点、纯数字文本、混合文本、缺失与空文本的口径。
     */
    @Test
    void numExtraction() throws Exception {
        JsonNode node = MAPPER.readTree(
                "{\"all\":88,\"love\":\"90\",\"career\":\"85分\",\"wealth\":null,\"cn\":\"八五\"}");

        assertEquals(88, invokeNum(node, "all"), "数字节点应取原值");
        assertEquals(90, invokeNum(node, "love"), "纯数字文本应提取数值");
        assertEquals(85, invokeNum(node, "career"), "混合文本应剔除非数字后提取");
        assertEquals(0, invokeNum(node, "cn"), "中文数字无 ASCII 数字，剔除后为空应按 0");
        assertEquals(0, invokeNum(node, "wealth"), "null 节点应返回 0");
        assertEquals(0, invokeNum(node, "missing"), "缺失节点应返回 0");
    }

    /**
     * 空参数直接返回空，不触发查询。
     */
    @Test
    void getBlankArgumentsReturnNull() {
        OnlineHoroscopeProvider provider = new OnlineHoroscopeProvider();

        assertNull(provider.get(null, "today"), "空星座应返回空");
        assertNull(provider.get("白羊座", null), "空周期应返回空");
    }

    /**
     * 反射调用私有静态 normalizeType(String)。
     */
    private static String invokeNormalizeType(String type) throws Exception {
        Method method = OnlineHoroscopeProvider.class.getDeclaredMethod("normalizeType", String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, type);
    }

    /**
     * 反射调用私有静态 num(JsonNode, String)。
     */
    private static int invokeNum(JsonNode node, String key) throws Exception {
        Method method = OnlineHoroscopeProvider.class.getDeclaredMethod("num",
                JsonNode.class, String.class);
        method.setAccessible(true);
        return (int) method.invoke(null, node, key);
    }
}
