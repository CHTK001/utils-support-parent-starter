package com.chua.common.support.datasearch.weather.spi.impl;

import com.chua.common.support.datasearch.weather.model.DailyForecast;
import com.chua.common.support.datasearch.weather.model.HourlyWeather;
import com.chua.common.support.datasearch.weather.model.WeatherInfo;
import com.chua.common.support.datasearch.weather.spi.WeatherProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OpenMeteoWeatherProvider} 单元测试：名称、SPI 注册、坐标/城市守卫、
 * 逐小时/逐日平行数组解析、按日归组、WMO 描述与实体防御性拷贝。
 *
 * <p>离线口径：全部经反射调用实现内的离线纯函数，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OpenMeteoWeatherProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 空坐标返回空，不触发查询。
     */
    @Test
    void blankCoordinatesReturnNull() {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertNull(provider.getWeather((Double) null, 116.4, 1), "纬度为空应返回空");
        assertNull(provider.getWeather(39.9, null, 1), "经度为空应返回空");
    }

    /**
     * parseDaily：time 非数组时返回空列表。
     */
    @Test
    void parseDailyReturnsEmptyForNonArrayTime() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"time\":\"2026-01-01\"}");

        assertTrue(invokeParseDaily(provider, node).isEmpty(), "time 非数组应返回空列表");
    }

    /**
     * SPI 注册：索引含 2 个实现，扩展名集合为 OPEN-METEO / WTTR-IN。
     */
    @Test
    void spiRegistration() {
        var names = ServiceProvider.of(WeatherProvider.class).getExtensions();

        assertEquals(java.util.Set.of("OPEN-METEO", "WTTR-IN"), names,
                "注册名集合应与索引一致");
        assertNotNull(ServiceProvider.of(WeatherProvider.class).getExtension("open-meteo"));
        assertNotNull(ServiceProvider.of(WeatherProvider.class).getExtension("wttr-in"));
    }

    /**
     * attachHourly 按日期把逐小时点归入对应逐日预报。
     */
    @Test
    void attachHourlyGroupsPointsByDate() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        DailyForecast day1 = new DailyForecast();
        day1.setDate("2026-01-01");
        DailyForecast day2 = new DailyForecast();
        day2.setDate("2026-01-02");
        List<DailyForecast> forecast = List.of(day1, day2);
        List<HourlyWeather> hourly = List.of(
                hourly("2026-01-01T01:00"), hourly("2026-01-01T02:00"), hourly("2026-01-02T01:00"));

        invokeAttachHourly(provider, forecast, hourly);

        assertEquals(2, day1.getHourly().size(), "第一天应归入 2 个逐小时点");
        assertEquals(1, day2.getHourly().size(), "第二天应归入 1 个逐小时点");
    }

    /**
     * text / num / intVal 助手对缺失、空与有效节点的口径。
     */
    @Test
    void nodeHelpersHandleMissingAndPresentNodes() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"s\":\"x\",\"n\":5,\"i\":7}");

        assertNull(invokeText(provider, node.path("missing")), "缺失文本应返回空");
        assertEquals("x", invokeText(provider, node.path("s")), "有效文本应返回原值");
        assertNull(invokeNum(provider, node.path("missing")), "缺失数值应返回空");
        assertEquals(5.0, invokeNum(provider, node.path("n")), 1e-9);
        assertNull(invokeIntVal(provider, node.path("missing")), "缺失整数应返回空");
        assertEquals(7, invokeIntVal(provider, node.path("i")));
    }

    /**
     * 空城市返回空，不触发地理编码。
     */
    @Test
    void blankCityReturnsNull() {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertNull(provider.getWeather((String) null), "null 城市应返回空");
        assertNull(provider.getWeather(""), "空城市应返回空");
        assertNull(provider.getWeather("   "), "空白城市应返回空");
    }

    /**
     * parseHourly：平行数组按下标映射为逐小时点。
     */
    @Test
    void parseHourlyMapsParallelArrays() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"time\":[\"2026-01-01T00:00\"],"
                + "\"temperature_2m\":[5.5],\"apparent_temperature\":[4.0],"
                + "\"relative_humidity_2m\":[80],\"weather_code\":[61],"
                + "\"wind_speed_10m\":[12.0],\"wind_direction_10m\":[90],"
                + "\"precipitation\":[0.3],\"precipitation_probability\":[70]}");

        List<HourlyWeather> hourly = invokeParseHourly(provider, node);

        assertEquals(1, hourly.size());
        HourlyWeather hw = hourly.get(0);
        assertEquals("2026-01-01T00:00", hw.getTime());
        assertEquals(5.5, hw.getTempC(), 1e-9);
        assertEquals(4.0, hw.getFeelsLikeC(), 1e-9);
        assertEquals(80, hw.getHumidity());
        assertEquals(61, hw.getWeatherCode());
        assertEquals("雨", hw.getWeatherDesc(), "天气码应映射为中文描述");
        assertEquals(12.0, hw.getWindSpeedKmph(), 1e-9);
        assertEquals(90.0, hw.getWindDirection(), 1e-9);
        assertEquals(0.3, hw.getPrecipitation(), 1e-9);
        assertEquals(70, hw.getPrecipitationProbability());
    }

    /**
     * WeatherInfo 对逐小时 / 逐日列表做防御性拷贝，空值语义保留。
     */
    @Test
    void weatherInfoDefensivelyCopiesLists() {
        HourlyWeather hw = hourly("2026-01-01T00:00");
        DailyForecast df = new DailyForecast();
        df.setDate("2026-01-01");
        WeatherInfo info = new WeatherInfo("北京", 1.0, 2.0, 3.0, 4.0, 5, 6, "晴", 0,
                7.0, 8.0, 9, "t", "open-meteo", List.of(hw), List.of(df));

        assertEquals(1, info.hourly().size());
        assertThrows(UnsupportedOperationException.class,
                () -> info.hourly().add(hw), "逐小时列表应为不可变拷贝");
        assertThrows(UnsupportedOperationException.class,
                () -> info.forecast().add(df), "逐日列表应为不可变拷贝");

        WeatherInfo nullable = new WeatherInfo("北京", null, null, null, null, null, null,
                null, null, null, null, null, null, "open-meteo", null, null);
        assertNull(nullable.hourly(), "空逐小时应保留空语义");
        assertNull(nullable.forecast(), "空逐日应保留空语义");
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsOpenMeteo() {
        assertEquals("open-meteo", new OpenMeteoWeatherProvider().name());
    }

    /**
     * describeWmo 覆盖各天气类别。
     */
    @Test
    void describeWmoMapsAllCategories() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertEquals("晴", invokeDescribeWmo(provider, 0));
        assertEquals("基本晴", invokeDescribeWmo(provider, 1));
        assertEquals("少云", invokeDescribeWmo(provider, 2));
        assertEquals("阴", invokeDescribeWmo(provider, 3));
        assertEquals("雾", invokeDescribeWmo(provider, 45));
        assertEquals("毛毛雨", invokeDescribeWmo(provider, 51));
        assertEquals("雨", invokeDescribeWmo(provider, 61));
        assertEquals("雪", invokeDescribeWmo(provider, 71));
        assertEquals("阵雨", invokeDescribeWmo(provider, 80));
        assertEquals("阵雪", invokeDescribeWmo(provider, 85));
        assertEquals("雷暴", invokeDescribeWmo(provider, 95));
        assertEquals("未知", invokeDescribeWmo(provider, 10), "未覆盖的码应回落未知");
    }

    /**
     * parseHourly：time 非数组时返回空列表。
     */
    @Test
    void parseHourlyReturnsEmptyForNonArrayTime() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertTrue(invokeParseHourly(provider, MAPPER.readTree("{\"time\":\"x\"}")).isEmpty(),
                "time 非数组应返回空列表");
    }

    /**
     * parseDaily：逐日平行数组完整映射。
     */
    @Test
    void parseDailyMapsFields() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"time\":[\"2026-01-01\"],\"weather_code\":[3],"
                + "\"temperature_2m_max\":[12.5],\"temperature_2m_min\":[1.5],"
                + "\"apparent_temperature_max\":[11.0],\"apparent_temperature_min\":[0.5],"
                + "\"precipitation_sum\":[0.2],\"precipitation_probability_max\":[40],"
                + "\"wind_speed_10m_max\":[15.0],\"wind_direction_10m_dominant\":[180],"
                + "\"uv_index_max\":[3.5],\"sunrise\":[\"2026-01-01T07:30\"],"
                + "\"sunset\":[\"2026-01-01T17:10\"]}");

        List<DailyForecast> daily = invokeParseDaily(provider, node);

        assertEquals(1, daily.size());
        DailyForecast df = daily.get(0);
        assertEquals("2026-01-01", df.getDate());
        assertEquals(3, df.getWeatherCode());
        assertEquals(12.5, df.getMaxTempC(), 1e-9);
        assertEquals(1.5, df.getMinTempC(), 1e-9);
        assertEquals(11.0, df.getFeelsLikeMaxC(), 1e-9);
        assertEquals(0.5, df.getFeelsLikeMinC(), 1e-9);
        assertEquals(0.2, df.getPrecipitation(), 1e-9);
        assertEquals(40, df.getPrecipitationProbability());
        assertEquals(15.0, df.getWindSpeedKmph(), 1e-9);
        assertEquals(180.0, df.getWindDirection(), 1e-9);
        assertEquals(3.5, df.getUvIndex(), 1e-9);
        assertEquals("2026-01-01T07:30", df.getSunrise());
        assertEquals("2026-01-01T17:10", df.getSunset());
    }

    /**
     * encode：城市名按 UTF-8 百分号编码。
     */
    @Test
    void encodeProducesCorrectUrlEncoding() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertEquals("a+b", invokeEncode(provider, "a b"), "空格应编码为 +");
        assertEquals("%E5%8C%97%E4%BA%AC", invokeEncode(provider, "北京"), "中文应按 UTF-8 编码");
    }

    /**
     * attachHourly 对空输入为无操作。
     */
    @Test
    void attachHourlyNoopForEmptyInputs() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        DailyForecast day = new DailyForecast();
        day.setDate("2026-01-01");

        invokeAttachHourly(provider, List.of(), List.of(hourly("2026-01-01T00:00")));
        assertNull(day.getHourly(), "空逐日输入不应写入");

        DailyForecast other = new DailyForecast();
        other.setDate("2026-01-01");
        invokeAttachHourly(provider, List.of(other), List.of());
        assertNull(other.getHourly(), "空逐小时输入不应写入");
    }

    /**
     * 构造逐小时点。
     *
     * @param time 时间
     * @return 逐小时点
     */
    private static HourlyWeather hourly(String time) {
        HourlyWeather hw = new HourlyWeather();
        hw.setTime(time);
        return hw;
    }

    /**
     * 反射调用私有 parseHourly(JsonNode)。
     */
    private static List<HourlyWeather> invokeParseHourly(OpenMeteoWeatherProvider provider,
                                                         JsonNode node) throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("parseHourly", JsonNode.class);
        method.setAccessible(true);
        return (List<HourlyWeather>) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 parseDaily(JsonNode)。
     */
    private static List<DailyForecast> invokeParseDaily(OpenMeteoWeatherProvider provider,
                                                        JsonNode node) throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("parseDaily", JsonNode.class);
        method.setAccessible(true);
        return (List<DailyForecast>) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 attachHourly(List, List)。
     */
    private static void invokeAttachHourly(OpenMeteoWeatherProvider provider,
                                           List<DailyForecast> forecast,
                                           List<HourlyWeather> hourly) throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("attachHourly",
                List.class, List.class);
        method.setAccessible(true);
        method.invoke(provider, forecast, hourly);
    }

    /**
     * 反射调用私有 describeWmo(int)。
     */
    private static String invokeDescribeWmo(OpenMeteoWeatherProvider provider, int code)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("describeWmo", int.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, code);
    }

    /**
     * 反射调用私有 encode(String)。
     */
    private static String invokeEncode(OpenMeteoWeatherProvider provider, String city)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("encode", String.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, city);
    }

    /**
     * 反射调用私有 text(JsonNode)。
     */
    private static String invokeText(OpenMeteoWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("text", JsonNode.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 num(JsonNode)。
     */
    private static Double invokeNum(OpenMeteoWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("num", JsonNode.class);
        method.setAccessible(true);
        return (Double) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 intVal(JsonNode)。
     */
    private static Integer invokeIntVal(OpenMeteoWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("intVal", JsonNode.class);
        method.setAccessible(true);
        return (Integer) method.invoke(provider, node);
    }
}
