package com.chua.common.support.network.ip;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IpPosition} 门户测试：默认空实现回落与契约默认方法。
 *
 * <p>门户入口 = {@code ServiceProvider.of(IpPosition.class).getExtension(name)}。
 * 本类所在模块只有默认实现 {@code none}（真实数据源在各自 ipv4 数据模块，
 * 本机无归属地库文件，真实归属地查询标未实测）。断言落在业务结论上：
 * 注册表含 NONE、未知实现回落默认空实现而不是 null、查询恒返回 null、
 * getCity/reverseGeocode 恒返回 {@link GeoCity#EMPTY}（契约默认方法口径）、
 * distance 同点为 0 且北京到上海量级正确、inCircle 近真远假。</p>
 */
class IpPositionTest {

    @Test
    void noneIsRegisteredAndUnknownFallsBackToDefault() {
        Set<String> names = ServiceProvider.of(IpPosition.class).getExtensions();
        assertTrue(names.contains("NONE"), "注册表必须含 NONE，实际 " + names);

        IpPosition byNone = ServiceProvider.of(IpPosition.class).getExtension("none");
        assertNotNull(byNone);
        assertEquals(NoneIpPosition.class, byNone.getClass());
        assertEquals(IpPosition.NONE, byNone.getType());

        // @SpiDefault：未装配任何真实数据源时未知名回落空实现，不返回 null
        IpPosition unknown = ServiceProvider.of(IpPosition.class).getExtension("no-such-ipdb");
        assertNotNull(unknown, "未知实现必须回落默认空实现，不得返回 null");
        assertEquals(NoneIpPosition.class, unknown.getClass());
        assertEquals(IpPosition.NONE, unknown.getType());
    }

    @Test
    void queryAlwaysReturnsNullAndCityIsEmpty() {
        IpPosition position = new NoneIpPosition();
        assertNull(position.query("8.8.8.8"), "空实现查询必须恒返回 null");
        assertNull(position.query("127.0.0.1"));
        assertNull(position.query(null));
        assertNull(position.query(""));

        assertSame(GeoCity.EMPTY, position.getCity("8.8.8.8"),
                "查不到时 getCity 必须回 GeoCity.EMPTY（契约默认方法）");
        assertSame(GeoCity.EMPTY, position.reverseGeocode(39.9042, 116.4074),
                "默认实现反向解析必须回 GeoCity.EMPTY");
    }

    @Test
    void contractDistanceAndCircleMath() {
        IpPosition position = new NoneIpPosition();
        assertEquals(0.0, position.distance(39.9042, 116.4074, 39.9042, 116.4074), 0.001,
                "同点距离必须为 0");
        double bjToSh = position.distance(39.9042, 116.4074, 31.2304, 121.4737);
        assertTrue(bjToSh > 1_000_000 && bjToSh < 1_150_000,
                "北京到上海直线距离必须在 1000–1150 km 量级，实际 " + (int) bjToSh);

        assertTrue(position.inCircle(39.9042, 116.4074, 39.91, 116.40, 5000),
                "5km 半径必须包含邻近点");
        assertFalse(position.inCircle(39.9042, 116.4074, 31.2304, 121.4737, 5000),
                "5km 半径不得包含上海");
    }
}
