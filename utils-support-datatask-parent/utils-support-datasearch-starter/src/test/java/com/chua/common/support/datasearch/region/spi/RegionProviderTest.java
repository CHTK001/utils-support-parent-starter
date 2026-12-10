package com.chua.common.support.datasearch.region.spi;

import com.chua.common.support.datasearch.region.spi.impl.AlibabaRegionProvider;

import com.chua.common.support.datasearch.region.model.RegionInfo;
import com.chua.common.support.datasearch.region.spi.RegionProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AlibabaRegionProvider} 单元测试：名称、SPI 注册、级别映射、
 * geoAtlas 响应解析（含退化输入）、会话缓存容器与默认层级。
 *
 * <p>离线口径：解析为私有纯函数，经反射断言；不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class RegionProviderTest {

    /**
     * level 字符串到层级数字的映射。
     */
    @Test
    void mapLevelMapping() throws Exception {
        assertEquals(1, invokeMapLevel("province"), "province 应映射为 1");
        assertEquals(2, invokeMapLevel("city"), "city 应映射为 2");
        assertEquals(3, invokeMapLevel("district"), "district 应映射为 3");
        assertEquals(4, invokeMapLevel("street"), "street 应映射为 4");
        assertEquals(0, invokeMapLevel(null), "null 应映射为 0");
        assertEquals(0, invokeMapLevel("unknown"), "未知级别应映射为 0");
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(RegionProvider.class).getExtensions()
                        .contains("ALIBABA"),
                "getExtensions 应返回大写注册名集合");
        RegionProvider provider = ServiceProvider.of(RegionProvider.class)
                .getExtension("alibaba");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(AlibabaRegionProvider.class, provider);
    }

    /**
     * parse 退化输入：非法 JSON、缺 features、properties 空对象均返回空列表。
     */
    @Test
    void parseDegenerateInputs() throws Exception {
        AlibabaRegionProvider provider = new AlibabaRegionProvider();

        assertTrue(invokeParse(provider, "not-json").isEmpty(), "非法 JSON 应返回空列表");
        assertTrue(invokeParse(provider, "{}").isEmpty(), "缺 features 应返回空列表");
        assertTrue(invokeParse(provider, "{\"features\":[]}").isEmpty(), "空 features 应返回空列表");
        assertTrue(invokeParse(provider, "{\"features\":[{\"properties\":{}}]}").isEmpty(),
                "properties 为空对象的要素应被跳过");
    }

    /**
     * parse：geoAtlas 响应字段完整映射。
     */
    @Test
    void parseGeoAtlasJson() throws Exception {
        AlibabaRegionProvider provider = new AlibabaRegionProvider();
        String json = "{\"features\":[{\"properties\":{\"adcode\":\"110000\",\"name\":\"北京市\","
                + "\"level\":\"province\",\"parent\":{\"adcode\":\"100000\"},\"center\":[116.4,39.9]}}]}";

        List<RegionInfo> regions = invokeParse(provider, json);

        assertEquals(1, regions.size(), "应解析出 1 个行政区划");
        RegionInfo region = regions.get(0);
        assertEquals("110000", region.getAdcode());
        assertEquals("北京市", region.getName());
        assertEquals(1, region.getLevel());
        assertEquals("province", region.getLevelName());
        assertEquals("100000", region.getParent());
        assertEquals(116.4, region.getLng(), 1e-9);
        assertEquals(39.9, region.getLat(), 1e-9);
    }

    /**
     * 会话级缓存容器存在。
     */
    @Test
    void cacheContainerExists() throws Exception {
        Field field = AlibabaRegionProvider.class.getDeclaredField("CACHE");
        field.setAccessible(true);
        Object cache = field.get(null);

        assertNotNull(cache, "会话级缓存容器应存在");
        assertTrue(cache instanceof Map, "缓存应为映射容器");
    }

    /**
     * name() 与构造层级默认值。
     */
    @Test
    void nameAndDefaultLevel() throws Exception {
        assertEquals("alibaba", new AlibabaRegionProvider().name());

        AlibabaRegionProvider provider = new AlibabaRegionProvider(4);
        Field levelField = AlibabaRegionProvider.class.getDeclaredField("defaultLevel");
        levelField.setAccessible(true);
        assertEquals(4, levelField.getInt(provider), "构造层级应写入默认值");

        assertEquals(2, levelField.getInt(new AlibabaRegionProvider()), "无参构造默认层级应为 2");
    }

    /**
     * 反射调用私有静态 mapLevel(String)。
     */
    private static int invokeMapLevel(String lv) throws Exception {
        Method method = AlibabaRegionProvider.class.getDeclaredMethod("mapLevel", String.class);
        method.setAccessible(true);
        return (int) method.invoke(null, lv);
    }

    /**
     * 反射调用私有 parse(String)。
     */
    private static List<RegionInfo> invokeParse(AlibabaRegionProvider provider, String json)
            throws Exception {
        Method method = AlibabaRegionProvider.class.getDeclaredMethod("parse", String.class);
        method.setAccessible(true);
        return (List<RegionInfo>) method.invoke(provider, json);
    }
}
