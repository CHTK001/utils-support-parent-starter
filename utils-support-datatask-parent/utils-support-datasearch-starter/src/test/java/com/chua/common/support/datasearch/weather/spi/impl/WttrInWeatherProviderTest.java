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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WttrInWeatherProvider} 单元测试：名称、SPI 注册、城市守卫、
 * j1 响应解析、逐小时采样戳换算与降级口径。
 *
 * <p>离线口径：全部经反射调用实现内的离线纯函数，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class WttrInWeatherProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * parseHourly：3 小时间隔采样戳换算为统一时间并映射字段。
     */
    @Test
    void parseHourlyConvertsSamplingStamps() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        JsonNode node = MAPPER.readTree("["
                + "{\"time\":\"0\",\"tempC\":\"1\",\"FeelsLikeC\":\"0\",\"humidity\":\"85\","
                + "\"windspeedKmph\":\"8\",\"winddirDegree\":\"180\",\"precipMM\":\"0.0\","
                + "\"chanceofrain\":\"10\",\"weatherDesc\":[{\"value\":\"Clear\"}]},"
                + "{\"time\":\"300\"},"
                + "{\"time\":\"2100\"}]");

        List<HourlyWeather> hourly = invokeParseHourly(provider, node, "2026-01-01");

        assertEquals(3, hourly.size());
        HourlyWeather first = hourly.get(0);
        assertEquals("2026-01-01T00:00", first.getTime(), "0 应换算为 00:00");
        assertEquals(1.0, first.getTempC(), 1e-9);
        assertEquals(0.0, first.getFeelsLikeC(), 1e-9);
        assertEquals(85, first.getHumidity());
        assertEquals(8.0, first.getWindSpeedKmph(), 1e-9);
        assertEquals(180.0, first.getWindDirection(), 1e-9);
        assertEquals(0.0, first.getPrecipitation(), 1e-9);
        assertEquals(10, first.getPrecipitationProbability());
        assertEquals("Clear", first.getWeatherDesc());
        assertEquals("2026-01-01T03:00", hourly.get(1).getTime(), "300 应换算为 03:00");
        assertEquals("2026-01-01T21:00", hourly.get(2).getTime(), "2100 应换算为 21:00");
    }

    /**
     * SPI 注册：扩展名集合含 wttr-in 与 open-meteo。
     */
    @Test
    void spiRegistration() {
        var names = ServiceProvider.of(WeatherProvider.class).getExtensions();

        assertEquals(java.util.Set.of("OPEN-METEO", "WTTR-IN"), names,
                "注册名集合应与索引一致");
        assertNotNull(ServiceProvider.of(WeatherProvider.class).getExtension("wttr-in"));
    }

    /**
     * parse：完整 j1 响应解析为天气实体（实况 + 逐日 + 当天逐小时）。
     */
    @Test
    void parseMapsFullJ1Response() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        String json = "{\"current_condition\":[{\"temp_C\":\"5\",\"FeelsLikeC\":\"3\","
                + "\"humidity\":\"80\",\"cloudcover\":\"20\","
                + "\"weatherDesc\":[{\"value\":\"Partly cloudy\"}],"
                + "\"windspeedKmph\":\"12\",\"winddirDegree\":\"90\",\"pressure\":\"1015\","
                + "\"observation_time\":\"07:00 AM\"}],"
                + "\"weather\":[{\"date\":\"2026-01-01\",\"maxtempC\":\"10\",\"mintempC\":\"0\","
                + "\"avgtempC\":\"5\",\"uvIndex\":\"3\",\"sunHour\":\"8.0\","
                + "\"hourly\":[{\"time\":\"0\",\"tempC\":\"1\"}]}]}";

        WeatherInfo info = invokeParse(provider, json, "北京");

        assertNotNull(info, "完整响应应解析成功");
        assertEquals("北京", info.city());
        assertEquals(5.0, info.tempC(), 1e-9);
        assertEquals(3.0, info.feelsLikeC(), 1e-9);
        assertEquals(80, info.humidity());
        assertEquals(20, info.cloudcover());
        assertEquals("Partly cloudy", info.weatherDesc());
        assertEquals(12.0, info.windSpeedKmph(), 1e-9);
        assertEquals(90.0, info.windDirection(), 1e-9);
        assertEquals(1015, info.pressure());
        assertEquals("07:00 AM", info.observationTime());
        assertEquals("wttr-in", info.source());
        assertNull(info.weatherCode(), "wttr.in 无 WMO 码应留空");

        assertEquals(1, info.forecast().size());
        DailyForecast day = info.forecast().get(0);
        assertEquals("2026-01-01", day.getDate());
        assertEquals(10.0, day.getMaxTempC(), 1e-9);
        assertEquals(0.0, day.getMinTempC(), 1e-9);
        assertEquals(5.0, day.getAvgTempC(), 1e-9);
        assertEquals(3.0, day.getUvIndex(), 1e-9);
        assertEquals("8.0", day.getSunHour());
        assertEquals(1, info.hourly().size(), "当天逐小时应取首日采样");
        assertEquals("2026-01-01T00:00", info.hourly().get(0).getTime());
    }

    /**
     * num / intVal 助手对缺失与有效节点的口径。
     */
    @Test
    void nodeHelpersHandleMissingAndPresentNodes() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"n\":5,\"i\":7}");

        assertNull(invokeNum(provider, node.path("missing")), "缺失数值应返回空");
        assertEquals(5.0, invokeNum(provider, node.path("n")), 1e-9);
        assertNull(invokeIntVal(provider, node.path("missing")), "缺失整数应返回空");
        assertEquals(7, invokeIntVal(provider, node.path("i")));
    }

    /**
     * 空城市返回空，不触发查询。
     */
    @Test
    void blankCityReturnsNull() {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertNull(provider.getWeather((String) null), "null 城市应返回空");
        assertNull(provider.getWeather(""), "空城市应返回空");
        assertNull(provider.getWeather("   "), "空白城市应返回空");
    }

    /**
     * parseHourly：hourly 非数组时返回空列表。
     */
    @Test
    void parseHourlyReturnsEmptyForNonArray() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertTrue(invokeParseHourly(provider, MAPPER.readTree("{\"x\":1}"), "2026-01-01").isEmpty(),
                "hourly 非数组应返回空列表");
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsWttrIn() {
        assertEquals("wttr-in", new WttrInWeatherProvider().name());
    }

    /**
     * toIsoTime：采样戳换算与非法输入口径。
     */
    @Test
    void toIsoTimeConvertsStamps() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertEquals("2026-01-01T00:00", invokeToIsoTime(provider, "2026-01-01", "0"));
        assertEquals("2026-01-01T03:00", invokeToIsoTime(provider, "2026-01-01", "300"));
        assertEquals("2026-01-01T21:00", invokeToIsoTime(provider, "2026-01-01", "2100"));
        assertNull(invokeToIsoTime(provider, "2026-01-01", "abc"), "非数字采样戳应返回空");
        assertNull(invokeToIsoTime(provider, null, "0"), "日期为空应返回空");
        assertNull(invokeToIsoTime(provider, "2026-01-01", null), "采样戳为空应返回空");
    }

    /**
     * parse：空响应或缺少 current_condition 时返回空。
     */
    @Test
    void parseReturnsNullForEmptyOrMissingCurrent() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertNull(invokeParse(provider, "", "北京"), "空响应应返回空");
        assertNull(invokeParse(provider, "{}", "北京"), "缺 current_condition 应返回空");
    }

    /**
     * parse：缺少 weatherDesc 时描述留空但整体仍解析成功。
     */
    @Test
    void parseHandlesMissingWeatherDesc() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        String json = "{\"current_condition\":[{\"temp_C\":\"5\"}],\"weather\":[]}";

        WeatherInfo info = invokeParse(provider, json, "北京");

        assertNotNull(info, "缺 weatherDesc 不应导致解析失败");
        assertNull(info.weatherDesc(), "缺失描述应为空");
        assertEquals(5.0, info.tempC(), 1e-9);
    }

    /**
     * parseForecast：weather 非数组时返回空列表。
     */
    @Test
    void parseForecastReturnsEmptyForNonArray() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertTrue(invokeParseForecast(provider, MAPPER.readTree("{\"x\":1}")).isEmpty(),
                "weather 非数组应返回空列表");
    }

    /**
     * 反射调用私有 parse(String, String)。
     */
    private static WeatherInfo invokeParse(WttrInWeatherProvider provider, String json, String city)
            throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("parse",
                String.class, String.class);
        method.setAccessible(true);
        return (WeatherInfo) method.invoke(provider, json, city);
    }

    /**
     * 反射调用私有 parseForecast(JsonNode)。
     */
    private static List<DailyForecast> invokeParseForecast(WttrInWeatherProvider provider,
                                                           JsonNode node) throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("parseForecast", JsonNode.class);
        method.setAccessible(true);
        return (List<DailyForecast>) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 parseHourly(JsonNode, String)。
     */
    private static List<HourlyWeather> invokeParseHourly(WttrInWeatherProvider provider,
                                                         JsonNode node, String date) throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("parseHourly",
                JsonNode.class, String.class);
        method.setAccessible(true);
        return (List<HourlyWeather>) method.invoke(provider, node, date);
    }

    /**
     * 反射调用私有 toIsoTime(String, String)。
     */
    private static String invokeToIsoTime(WttrInWeatherProvider provider, String date, String raw)
            throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("toIsoTime",
                String.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, date, raw);
    }

    /**
     * 反射调用私有 num(JsonNode)。
     */
    private static Double invokeNum(WttrInWeatherProvider provider, JsonNode node) throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("num", JsonNode.class);
        method.setAccessible(true);
        return (Double) method.invoke(provider, node);
    }

    /**
     * 反射调用私有 intVal(JsonNode)。
     */
    private static Integer invokeIntVal(WttrInWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("intVal", JsonNode.class);
        method.setAccessible(true);
        return (Integer) method.invoke(provider, node);
    }
}
