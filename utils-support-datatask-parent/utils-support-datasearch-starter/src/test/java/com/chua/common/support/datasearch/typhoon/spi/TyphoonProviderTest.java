package com.chua.common.support.datasearch.typhoon.spi;

import com.chua.common.support.datasearch.typhoon.spi.impl.ZhejiangTyphoonProvider;

import com.chua.common.support.datasearch.typhoon.model.TyphoonActivity;
import com.chua.common.support.datasearch.typhoon.model.TyphoonDetail;
import com.chua.common.support.datasearch.typhoon.spi.TyphoonProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ZhejiangTyphoonProvider} 单元测试：名称、SPI 注册、
 * 活跃列表 / 详情缓存命中（不触网）与空编号守卫。
 *
 * <p>离线口径：通过反射注入缓存，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TyphoonProviderTest {

    /**
     * 缓存命中时直接返回注入的活跃列表，不触网。
     */
    @Test
    void cachedActiveListReturnedWithoutNetwork() throws Exception {
        ZhejiangTyphoonProvider provider = new ZhejiangTyphoonProvider();
        TyphoonActivity activity = new TyphoonActivity();
        activity.setTfid("202601");
        activity.setName("测试台风");
        List<TyphoonActivity> list = List.of(activity);
        injectCachedList(provider, list);

        List<TyphoonActivity> result = provider.getActiveTyphoons();

        assertSame(list, result, "缓存命中应原样返回注入列表");
        assertEquals("202601", result.get(0).getTfid());
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(TyphoonProvider.class).getExtensions()
                        .contains("ZHEJIANG-TYPHOON"),
                "getExtensions 应返回大写注册名集合");
        TyphoonProvider provider = ServiceProvider.of(TyphoonProvider.class)
                .getExtension("zhejiang-typhoon");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(ZhejiangTyphoonProvider.class, provider);
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsZhejiangTyphoon() {
        assertEquals("zhejiang-typhoon", new ZhejiangTyphoonProvider().name());
    }

    /**
     * 空编号返回空，不触发查询。
     */
    @Test
    void blankTfidReturnsNull() {
        ZhejiangTyphoonProvider provider = new ZhejiangTyphoonProvider();

        assertNull(provider.getTyphoon(null), "null 编号应返回空");
        assertNull(provider.getTyphoon("   "), "空白编号应返回空");
    }

    /**
     * 详情缓存命中时直接返回注入详情，不触网。
     */
    @Test
    void cachedDetailReturnedWithoutNetwork() throws Exception {
        ZhejiangTyphoonProvider provider = new ZhejiangTyphoonProvider();
        TyphoonDetail detail = new TyphoonDetail();
        detail.setTfid("202601");
        detail.setName("测试台风");
        injectCachedDetail(provider, "202601", detail);

        TyphoonDetail result = provider.getTyphoon("202601");

        assertSame(detail, result, "缓存命中应原样返回注入详情");
        assertEquals("测试台风", result.getName());
    }

    /**
     * 反射注入活跃列表缓存与时间戳。
     */
    private static void injectCachedList(ZhejiangTyphoonProvider provider,
                                         List<TyphoonActivity> list) throws Exception {
        Field listField = ZhejiangTyphoonProvider.class.getDeclaredField("cachedList");
        listField.setAccessible(true);
        listField.set(provider, list);
        Field atField = ZhejiangTyphoonProvider.class.getDeclaredField("listCachedAt");
        atField.setAccessible(true);
        atField.setLong(provider, System.currentTimeMillis());
    }

    /**
     * 反射注入详情缓存与时间戳。
     */
    private static void injectCachedDetail(ZhejiangTyphoonProvider provider, String tfid,
                                           TyphoonDetail detail) throws Exception {
        Field mapField = ZhejiangTyphoonProvider.class.getDeclaredField("cachedDetail");
        mapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, TyphoonDetail> map = (Map<String, TyphoonDetail>) mapField.get(provider);
        map.put(tfid, detail);
        Field atField = ZhejiangTyphoonProvider.class.getDeclaredField("detailCachedAt");
        atField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Long> at = (Map<String, Long>) atField.get(provider);
        at.put(tfid, System.currentTimeMillis());
    }
}
