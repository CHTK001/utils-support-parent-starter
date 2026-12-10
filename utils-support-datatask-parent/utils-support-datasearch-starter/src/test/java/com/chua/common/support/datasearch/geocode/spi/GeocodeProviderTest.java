package com.chua.common.support.datasearch.geocode.spi;

import com.chua.common.support.datasearch.geocode.spi.impl.BigDataCloudGeocodeProvider;

import com.chua.common.support.datasearch.geocode.spi.GeocodeProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BigDataCloudGeocodeProvider} 单元测试：名称、SPI 注册、
 * 逆编码地址拼接（区/市/省/国家顺序、空白段跳过、全缺失返回空）、
 * 空 IP 守卫。
 *
 * <p>离线口径：地址拼接为私有纯函数，经反射断言；不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class GeocodeProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsBigDataCloud() {
        assertEquals("bigdatacloud", new BigDataCloudGeocodeProvider().name());
    }

    /**
     * SPI 注册：索引中唯一实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(GeocodeProvider.class).getExtensions()
                        .contains("BIGDATACLOUD"),
                "getExtensions 应返回大写注册名集合");
        GeocodeProvider provider = ServiceProvider.of(GeocodeProvider.class)
                .getExtension("bigdatacloud");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(BigDataCloudGeocodeProvider.class, provider);
    }

    /**
     * buildAddress 跳过空白地址段，仅拼接有效部分。
     */
    @Test
    void buildAddressSkipsBlankParts() throws Exception {
        BigDataCloudGeocodeProvider provider = new BigDataCloudGeocodeProvider();
        JsonNode root = MAPPER.readTree(
                "{\"locality\":\"\",\"city\":\"上海\",\"principalSubdivision\":\" \",\"countryName\":null}");

        assertEquals("上海", invokeBuildAddress(provider, root), "空白段应被跳过");
    }

    /**
     * 所有地址段缺失时返回空。
     */
    @Test
    void buildAddressReturnsNullWhenAllMissing() throws Exception {
        BigDataCloudGeocodeProvider provider = new BigDataCloudGeocodeProvider();
        JsonNode root = MAPPER.readTree("{}");

        assertNull(invokeBuildAddress(provider, root), "全部缺失应返回空");
    }

    /**
     * append 跳过空段，非空段以「, 」拼接。
     */
    @Test
    void appendSkipsBlankAndJoinsWithComma() throws Exception {
        BigDataCloudGeocodeProvider provider = new BigDataCloudGeocodeProvider();
        StringBuilder sb = new StringBuilder();

        invokeAppend(provider, sb, null);
        invokeAppend(provider, sb, "");
        invokeAppend(provider, sb, "   ");
        invokeAppend(provider, sb, "北京");
        invokeAppend(provider, sb, "上海");

        assertEquals("北京, 上海", sb.toString(), "空段跳过，非空段以逗号拼接");
    }

    /**
     * buildAddress 按「区/市/省/国家」顺序组装。
     */
    @Test
    void buildAddressAssemblesInOrder() throws Exception {
        BigDataCloudGeocodeProvider provider = new BigDataCloudGeocodeProvider();
        JsonNode root = MAPPER.readTree(
                "{\"locality\":\"徐汇区\",\"city\":\"上海市\",\"principalSubdivision\":\"上海市\",\"countryName\":\"中国\"}");

        assertEquals("徐汇区, 上海市, 上海市, 中国", invokeBuildAddress(provider, root),
                "地址应按区/市/省/国家顺序组装");
    }

    /**
     * 空 IP 返回空，不触发定位。
     */
    @Test
    void blankIpReturnsNull() {
        BigDataCloudGeocodeProvider provider = new BigDataCloudGeocodeProvider();

        assertNull(provider.ipToAddress(null), "null IP 应返回空");
        assertNull(provider.ipToAddress(""), "空 IP 应返回空");
        assertNull(provider.ipToAddress("   "), "空白 IP 应返回空");
    }

    /**
     * 反射调用私有 buildAddress(JsonNode)。
     *
     * @param provider 目标实现
     * @param root     逆编码响应
     * @return 拼接地址
     */
    private static String invokeBuildAddress(BigDataCloudGeocodeProvider provider, JsonNode root)
            throws Exception {
        Method method = BigDataCloudGeocodeProvider.class.getDeclaredMethod("buildAddress", JsonNode.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, root);
    }

    /**
     * 反射调用私有 append(StringBuilder, String)。
     *
     * @param provider 目标实现
     * @param sb      拼接器
     * @param part    地址段
     */
    private static void invokeAppend(BigDataCloudGeocodeProvider provider, StringBuilder sb, String part)
            throws Exception {
        Method method = BigDataCloudGeocodeProvider.class.getDeclaredMethod("append",
                StringBuilder.class, String.class);
        method.setAccessible(true);
        method.invoke(provider, sb, part);
    }
}
