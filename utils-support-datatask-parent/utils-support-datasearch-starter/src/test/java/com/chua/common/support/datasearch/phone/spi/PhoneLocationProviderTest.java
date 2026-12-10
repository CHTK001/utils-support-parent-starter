package com.chua.common.support.datasearch.phone.spi;

import com.chua.common.support.datasearch.phone.spi.impl.OnlinePhoneLocationProvider;

import com.chua.common.support.datasearch.phone.model.PhoneLocationInfo;
import com.chua.common.support.datasearch.phone.spi.PhoneLocationProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnlinePhoneLocationProvider} 单元测试：名称、SPI 注册、
 * 非法号码守卫、内置前缀表兜底与运营商前缀识别口径。
 *
 * <p>离线口径：在线查询不调用（会触网），兜底逻辑经反射断言。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PhoneLocationProviderTest {

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(PhoneLocationProvider.class).getExtensions()
                        .contains("TENAPI"),
                "getExtensions 应返回大写注册名集合");
        PhoneLocationProvider provider = ServiceProvider.of(PhoneLocationProvider.class)
                .getExtension("tenapi");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OnlinePhoneLocationProvider.class, provider);
    }

    /**
     * 内置前缀表内容：常用号段命中属地与运营商。
     */
    @Test
    void prefixTableContent() throws Exception {
        Field field = OnlinePhoneLocationProvider.class.getDeclaredField("PREFIX_TABLE");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, PhoneLocationInfo> table = (Map<String, PhoneLocationInfo>) field.get(null);

        assertNotNull(table, "内置前缀表应存在");
        assertFalse(table.isEmpty(), "前缀表应含词条");
        PhoneLocationInfo hit = table.get("1380");
        assertNotNull(hit, "1380 前缀应命中");
        assertEquals("北京市", hit.getProvince());
        assertEquals("北京市", hit.getCity());
        assertEquals("中国移动", hit.getCarrier());
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsTenapi() {
        assertEquals("tenapi", new OnlinePhoneLocationProvider().name());
    }

    /**
     * 非法号码（null / 格式不符）返回空，不触发查询。
     */
    @Test
    void invalidPhoneReturnsNull() {
        OnlinePhoneLocationProvider provider = new OnlinePhoneLocationProvider();

        assertNull(provider.getLocation(null), "null 号码应返回空");
        assertNull(provider.getLocation("12345"), "位数不足应返回空");
        assertNull(provider.getLocation("21380013800"), "非 1 开头应返回空");
        assertNull(provider.getLocation("1380013800"), "11 位以下应返回空");
    }

    /**
     * 前 4 位命中内置前缀表时按兜底返回属地。
     */
    @Test
    void lookupFallbackPrefix4() throws Exception {
        OnlinePhoneLocationProvider provider = new OnlinePhoneLocationProvider();
        PhoneLocationInfo info = invokeLookupFallback(provider, "13801380000");

        assertNotNull(info, "前缀命中应返回兜底属地");
        assertEquals("北京市", info.getProvince());
        assertEquals("北京市", info.getCity());
        assertEquals("中国移动", info.getCarrier());
    }

    /**
     * 前 3 位运营商识别口径。
     */
    @Test
    void carrierByPrefix3() throws Exception {
        assertEquals("中国移动", invokeCarrierByPrefix3("138"), "13 段应为移动");
        assertEquals("中国移动", invokeCarrierByPrefix3("159"), "15 段应为移动");
        assertEquals("中国移动", invokeCarrierByPrefix3("186"), "18 段应为移动");
        assertEquals("中国联通", invokeCarrierByPrefix3("145"), "14 段应为联通");
        assertEquals("中国联通", invokeCarrierByPrefix3("166"), "16 段应为联通");
        assertEquals("中国联通", invokeCarrierByPrefix3("199"), "19 段应为联通");
        assertEquals("中国电信", invokeCarrierByPrefix3("173"), "17 段应为电信");
        assertNull(invokeCarrierByPrefix3("123"), "未知前缀应返回空");
    }

    /**
     * 反射调用私有 lookupFallback(String)。
     */
    private static PhoneLocationInfo invokeLookupFallback(OnlinePhoneLocationProvider provider,
                                                          String phone) throws Exception {
        Method method = OnlinePhoneLocationProvider.class.getDeclaredMethod("lookupFallback",
                String.class);
        method.setAccessible(true);
        return (PhoneLocationInfo) method.invoke(provider, phone);
    }

    /**
     * 反射调用私有静态 carrierByPrefix3(String)。
     */
    private static String invokeCarrierByPrefix3(String prefix) throws Exception {
        Method method = OnlinePhoneLocationProvider.class.getDeclaredMethod("carrierByPrefix3",
                String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, prefix);
    }
}
