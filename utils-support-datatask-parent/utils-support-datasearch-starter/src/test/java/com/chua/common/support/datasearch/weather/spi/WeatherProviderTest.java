package com.chua.common.support.datasearch.weather.spi;

import com.chua.common.support.datasearch.weather.model.DailyForecast;
import com.chua.common.support.datasearch.weather.model.HourlyWeather;
import com.chua.common.support.datasearch.weather.model.WeatherInfo;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WeatherProvider} 门户测试。
 *
 * <p>所有场景都从 {@link WeatherProvider} 公共入口进入，断言天气查询的业务边界
 * 或统一结果模型契约。外部天气接口没有可注入的端点配置，因此本类不以私有解析
 * 方法反射代替真实门户，也不把外网响应伪造成通过。</p>
 */
class WeatherProviderTest {

    @Test
    void providersRejectBlankCityWithoutProducingWeather() {
        for (String name : List.of("open-meteo", "wttr-in")) {
            WeatherProvider provider = ServiceProvider.of(WeatherProvider.class)
                    .getExtension(name);
            assertTrue(provider != null, "天气门户必须能取到 " + name + " 实现");
            assertNull(provider.getWeather(null), name + " 对 null 城市必须返回空结果");
            assertNull(provider.getWeather("  "), name + " 对空白城市必须返回空结果");
        }
    }

    @Test
    void openMeteoRejectsIncompleteCoordinateQuery() {
        WeatherProvider provider = ServiceProvider.of(WeatherProvider.class)
                .getExtension("open-meteo");

        assertTrue(provider != null, "open-meteo 天气门户必须已装配");
        assertNull(provider.getWeather(null, 116.4, 1),
                "缺少纬度时不能生成伪造天气结果");
        assertNull(provider.getWeather(39.9, null, 1),
                "缺少经度时不能生成伪造天气结果");
    }

    @Test
    void weatherInfoKeepsImmutableForecastContract() {
        HourlyWeather hourly = new HourlyWeather();
        hourly.setTime("2026-01-01T00:00");
        DailyForecast daily = new DailyForecast();
        daily.setDate("2026-01-01");

        WeatherInfo info = new WeatherInfo(
                "北京", 39.9, 116.4, 5.0, 3.0, 80, 20,
                "晴", 0, 8.0, 90.0, 1015, "00:00",
                "open-meteo", List.of(hourly), List.of(daily)
        );

        assertEquals(1, info.hourly().size());
        assertEquals("2026-01-01T00:00", info.hourly().getFirst().getTime());
        assertEquals(1, info.forecast().size());
        assertEquals("2026-01-01", info.forecast().getFirst().getDate());
        assertThrows(UnsupportedOperationException.class,
                () -> info.hourly().add(hourly),
                "天气门户结果的逐小时列表必须不可变");
        assertThrows(UnsupportedOperationException.class,
                () -> info.forecast().clear(),
                "天气门户结果的逐日列表必须不可变");

        WeatherInfo empty = new WeatherInfo(
                "北京", null, null, null, null, null, null,
                null, null, null, null, null, null,
                "open-meteo", null, null
        );
        assertNull(empty.hourly(),
                "没有逐小时数据时必须保留 null 语义");
        assertNull(empty.forecast(),
                "没有逐日数据时必须保留 null 语义");
    }
}
