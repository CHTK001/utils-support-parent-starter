package com.chua.common.support.datasearch.holiday.spi;

import com.chua.common.support.datasearch.holiday.spi.impl.OnlineHolidayProvider;

import com.chua.common.support.datasearch.holiday.spi.HolidayProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnlineHolidayProvider} 单元测试：名称、SPI 注册、
 * 内置兜底节假日判定与文本助手口径。
 *
 * <p>离线口径：通过反射注入年份缓存（直接使用内置 2026 兜底数据），
 * 不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class HolidayProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(HolidayProvider.class).getExtensions()
                        .contains("ONLINE"),
                "getExtensions 应返回大写注册名集合");
        HolidayProvider provider = ServiceProvider.of(HolidayProvider.class).getExtension("online");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OnlineHolidayProvider.class, provider);
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsOnline() {
        assertEquals("online", new OnlineHolidayProvider().name());
    }

    /**
     * 内置兜底数据下的节假日 / 调休 / 工作日判定。
     */
    @Test
    void fallbackHolidayJudgement() throws Exception {
        OnlineHolidayProvider provider = new OnlineHolidayProvider();
        injectFallbackCache(provider);

        assertTrue(provider.isHoliday(LocalDate.of(2026, 1, 1)), "元旦应为法定节假日");
        assertTrue(provider.isWorkday(LocalDate.of(2026, 1, 4)), "元旦调休上班应判定为上班");
        assertFalse(provider.isHoliday(LocalDate.of(2026, 1, 5)), "普通周日不应判定为节假日");

        var info = provider.getHoliday(LocalDate.of(2026, 1, 1));
        assertNotNull(info, "节假日信息应可查");
        assertEquals("元旦", info.getName());
        assertEquals("holiday", info.getType());

        assertTrue(provider.isWorkday(LocalDate.of(2026, 3, 2)), "普通周一应判定为上班");
    }

    /**
     * text 助手：缺失键产出空串，存在键取原值。
     */
    @Test
    void textMissingKeyReturnsEmptyString() throws Exception {
        JsonNode node = MAPPER.readTree("{\"name\":\"元旦\"}");

        assertEquals("", invokeText(node, "missing"), "缺失键应产出空串");
        assertEquals("元旦", invokeText(node, "name"), "存在键应取原值");
    }

    /**
     * 通过反射把内置 2026 兜底数据注入年份缓存，避免加载触发网络请求。
     *
     * @param provider 目标实现
     */
    private static void injectFallbackCache(OnlineHolidayProvider provider) throws Exception {
        Field fallbackField = OnlineHolidayProvider.class.getDeclaredField("FALLBACK_2026");
        fallbackField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, ?> fallback = (Map<String, ?>) fallbackField.get(null);
        Field cacheField = OnlineHolidayProvider.class.getDeclaredField("cache");
        cacheField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Integer, Map<String, ?>> cache = (Map<Integer, Map<String, ?>>) cacheField.get(provider);
        cache.put(2026, fallback);
    }

    /**
     * 反射调用私有静态 text(JsonNode, String)。
     */
    private static String invokeText(JsonNode node, String key) throws Exception {
        Method method = OnlineHolidayProvider.class.getDeclaredMethod("text",
                JsonNode.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, node, key);
    }
}
