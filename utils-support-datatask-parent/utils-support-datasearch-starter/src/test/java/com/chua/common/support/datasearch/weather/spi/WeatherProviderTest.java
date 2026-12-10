package com.chua.common.support.datasearch.weather.spi;

import com.chua.common.support.datasearch.weather.model.DailyForecast;
import com.chua.common.support.datasearch.weather.model.HourlyWeather;
import com.chua.common.support.datasearch.weather.model.WeatherInfo;
import com.chua.common.support.datasearch.weather.spi.impl.OpenMeteoWeatherProvider;
import com.chua.common.support.datasearch.weather.spi.impl.WttrInWeatherProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WeatherProvider} 门户测试：经 SPI 入口覆盖全部实现
 * （open-meteo 实况/逐小时/逐日、wttr.in j1），以及空参守卫、
 * 解析映射、按日归组、WMO 描述与实体防御性拷贝。
 *
 * <p>离线口径：全部经反射调用实现内的离线纯函数，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class WeatherProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * SPI 注册：索引含 2 个实现，扩展名集合为 OPEN-METEO / WTTR-IN。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(WeatherProvider.class).getExtensions();

        assertEquals(Set.of("OPEN-METEO", "WTTR-IN"), names, "注册名集合应与索引一致");
        assertNotNull(ServiceProvider.of(WeatherProvider.class).getExtension("open-meteo"));
        assertNotNull(ServiceProvider.of(WeatherProvider.class).getExtension("wttr-in"));
    }

    /**
     * 两个实现按城市查询：空城市都返回空且不触网。
     */
    @Test
    void blankCityReturnsNullForAllProviders() {
        WeatherProvider openMeteo = ServiceProvider.of(WeatherProvider.class).getExtension("open-meteo");
        WeatherProvider wttrIn = ServiceProvider.of(WeatherProvider.class).getExtension("wttr-in");

        assertNull(openMeteo.getWeather((String) null), "open-meteo null 城市应返回空");
        assertNull(openMeteo.getWeather("   "), "open-meteo 空白城市应返回空");
        assertNull(wttrIn.getWeather((String) null), "wttr-in null 城市应返回空");
        assertNull(wttrIn.getWeather(""), "wttr-in 空城市应返回空");
        assertNull(wttrIn.getWeather("   "), "wttr-in 空白城市应返回空");
    }

    /**
     * open-meteo：空坐标返回空。
     */
    @Test
    void blankCoordinatesReturnNull() {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertNull(provider.getWeather((Double) null, 116.4, 1), "纬度为空应返回空");
        assertNull(provider.getWeather(39.9, null, 1), "经度为空应返回空");
    }

    /**
     * open-meteo：parseHourly 按平行数组映射逐小时点。
     */
    @Test
    void openMeteoParseHourlyMapsParallelArrays() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"time\":[\"2026-01-01T00:00\"],"
                + "\"temperature_2m\":[5.5],\"apparent_temperature\":[4.0],"
                + "\"relative_humidity_2m\":[80],\"weather_code\":[61],"
                + "\"wind_speed_10m\":[12.0],\"wind_direction_10m\":[90],"
                + "\"precipitation\":[0.3],\"precipitation_probability\":[70]}");

        List<HourlyWeather> hourly = invokeOpenMeteoParseHourly(provider, node);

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
     * open-meteo：parseDaily 完整映射逐日字段。
     */
    @Test
    void openMeteoParseDailyMapsFields() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"time\":[\"2026-01-01\"],\"weather_code\":[3],"
                + "\"temperature_2m_max\":[12.5],\"temperature_2m_min\":[1.5],"
                + "\"apparent_temperature_max\":[11.0],\"apparent_temperature_min\":[0.5],"
                + "\"precipitation_sum\":[0.2],\"precipitation_probability_max\":[40],"
                + "\"wind_speed_10m_max\":[15.0],\"wind_direction_10m_dominant\":[180],"
                + "\"uv_index_max\":[3.5],\"sunrise\":[\"2026-01-01T07:30\"],"
                + "\"sunset\":[\"2026-01-01T17:10\"]}");

        List<DailyForecast> daily = invokeOpenMeteoParseDaily(provider, node);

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
     * open-meteo：time 非数组时逐小时 / 逐日均返回空列表。
     */
    @Test
    void openMeteoParseReturnsEmptyForNonArrayTime() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertTrue(invokeOpenMeteoParseHourly(provider, MAPPER.readTree("{\"time\":\"x\"}")).isEmpty(),
                "hourly time 非数组应返回空列表");
        assertTrue(invokeOpenMeteoParseDaily(provider, MAPPER.readTree("{\"time\":\"2026-01-01\"}")).isEmpty(),
                "daily time 非数组应返回空列表");
    }

    /**
     * open-meteo：attachHourly 按日期归组；空输入为无操作。
     */
    @Test
    void openMeteoAttachHourlyGroupsAndToleratesEmpty() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        DailyForecast day1 = new DailyForecast();
        day1.setDate("2026-01-01");
        DailyForecast day2 = new DailyForecast();
        day2.setDate("2026-01-02");
        invokeOpenMeteoAttachHourly(provider, List.of(day1, day2),
                List.of(openMeteoHourly("2026-01-01T01:00"),
                        openMeteoHourly("2026-01-01T02:00"),
                        openMeteoHourly("2026-01-02T01:00")));
        assertEquals(2, day1.getHourly().size(), "第一天应归入 2 个逐小时点");
        assertEquals(1, day2.getHourly().size(), "第二天应归入 1 个逐小时点");

        DailyForecast untouched = new DailyForecast();
        untouched.setDate("2026-01-03");
        invokeOpenMeteoAttachHourly(provider, List.of(), List.of(openMeteoHourly("2026-01-03T00:00")));
        assertNull(untouched.getHourly(), "空逐日输入不应写入");
        invokeOpenMeteoAttachHourly(provider, List.of(untouched), List.of());
        assertNull(untouched.getHourly(), "空逐小时输入不应写入");
    }

    /**
     * open-meteo：text / num / intVal 助手对缺失与有效节点的口径。
     */
    @Test
    void openMeteoNodeHelpersHandleMissingAndPresentNodes() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"s\":\"x\",\"n\":5,\"i\":7}");

        assertNull(invokeOpenMeteoText(provider, node.path("missing")), "缺失文本应返回空");
        assertEquals("x", invokeOpenMeteoText(provider, node.path("s")), "有效文本应返回原值");
        assertNull(invokeOpenMeteoNum(provider, node.path("missing")), "缺失数值应返回空");
        assertEquals(5.0, invokeOpenMeteoNum(provider, node.path("n")), 1e-9);
        assertNull(invokeOpenMeteoIntVal(provider, node.path("missing")), "缺失整数应返回空");
        assertEquals(7, invokeOpenMeteoIntVal(provider, node.path("i")));
    }

    /**
     * open-meteo：describeWmo 覆盖各天气类别，未覆盖码回落未知。
     */
    @Test
    void openMeteoDescribeWmoMapsAllCategories() throws Exception {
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
     * open-meteo：城市名按 UTF-8 百分号编码。
     */
    @Test
    void openMeteoEncodeProducesCorrectUrlEncoding() throws Exception {
        OpenMeteoWeatherProvider provider = new OpenMeteoWeatherProvider();

        assertEquals("a+b", invokeEncode(provider, "a b"), "空格应编码为 +");
        assertEquals("%E5%8C%97%E4%BA%AC", invokeEncode(provider, "北京"), "中文应按 UTF-8 编码");
    }

    /**
     * 实体：逐小时 / 逐日列表防御性拷贝，空值语义保留。
     */
    @Test
    void weatherInfoDefensivelyCopiesLists() {
        HourlyWeather hw = openMeteoHourly("2026-01-01T00:00");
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
     * wttr.in：3 小时间隔采样戳换算为统一时间并映射字段。
     */
    @Test
    void wttrInParseHourlyConvertsSamplingStamps() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        JsonNode node = MAPPER.readTree("["
                + "{\"time\":\"0\",\"tempC\":\"1\",\"FeelsLikeC\":\"0\",\"humidity\":\"85\","
                + "\"windspeedKmph\":\"8\",\"winddirDegree\":\"180\",\"precipMM\":\"0.0\","
                + "\"chanceofrain\":\"10\",\"weatherDesc\":[{\"value\":\"Clear\"}]},"
                + "{\"time\":\"300\"},"
                + "{\"time\":\"2100\"}]");

        List<HourlyWeather> hourly = invokeWttrParseHourly(provider, node, "2026-01-01");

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
     * wttr.in：完整 j1 响应解析为天气实体（实况 + 逐日 + 当天逐小时）。
     */
    @Test
    void wttrInParseMapsFullJ1Response() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        String json = "{\"current_condition\":[{\"temp_C\":\"5\",\"FeelsLikeC\":\"3\","
                + "\"humidity\":\"80\",\"cloudcover\":\"20\","
                + "\"weatherDesc\":[{\"value\":\"Partly cloudy\"}],"
                + "\"windspeedKmph\":\"12\",\"winddirDegree\":\"90\",\"pressure\":\"1015\","
                + "\"observation_time\":\"07:00 AM\"}],"
                + "\"weather\":[{\"date\":\"2026-01-01\",\"maxtempC\":\"10\",\"mintempC\":\"0\","
                + "\"avgtempC\":\"5\",\"uvIndex\":\"3\",\"sunHour\":\"8.0\","
                + "\"hourly\":[{\"time\":\"0\",\"tempC\":\"1\"}]}]}";

        WeatherInfo info = invokeWttrParse(provider, json, "北京");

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
     * wttr.in：num / intVal 助手对缺失与有效节点的口径。
     */
    @Test
    void wttrInNodeHelpersHandleMissingAndPresentNodes() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        JsonNode node = MAPPER.readTree("{\"n\":5,\"i\":7}");

        assertNull(invokeWttrNum(provider, node.path("missing")), "缺失数值应返回空");
        assertEquals(5.0, invokeWttrNum(provider, node.path("n")), 1e-9);
        assertNull(invokeWttrIntVal(provider, node.path("missing")), "缺失整数应返回空");
        assertEquals(7, invokeWttrIntVal(provider, node.path("i")));
    }

    /**
     * wttr.in：hourly 非数组时返回空列表。
     */
    @Test
    void wttrInParseHourlyReturnsEmptyForNonArray() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertTrue(invokeWttrParseHourly(provider, MAPPER.readTree("{\"x\":1}"), "2026-01-01").isEmpty(),
                "hourly 非数组应返回空列表");
    }

    /**
     * wttr.in：采样戳换算与非法输入口径。
     */
    @Test
    void wttrInToIsoTimeConvertsStamps() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertEquals("2026-01-01T00:00", invokeToIsoTime(provider, "2026-01-01", "0"));
        assertEquals("2026-01-01T03:00", invokeToIsoTime(provider, "2026-01-01", "300"));
        assertEquals("2026-01-01T21:00", invokeToIsoTime(provider, "2026-01-01", "2100"));
        assertNull(invokeToIsoTime(provider, "2026-01-01", "abc"), "非数字采样戳应返回空");
        assertNull(invokeToIsoTime(provider, null, "0"), "日期为空应返回空");
        assertNull(invokeToIsoTime(provider, "2026-01-01", null), "采样戳为空应返回空");
    }

    /**
     * wttr.in：空响应或缺少 current_condition 时返回空。
     */
    @Test
    void wttrInParseReturnsNullForEmptyOrMissingCurrent() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertNull(invokeWttrParse(provider, "", "北京"), "空响应应返回空");
        assertNull(invokeWttrParse(provider, "{}", "北京"), "缺 current_condition 应返回空");
    }

    /**
     * wttr.in：缺少 weatherDesc 时描述留空但整体仍解析成功。
     */
    @Test
    void wttrInParseHandlesMissingWeatherDesc() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();
        String json = "{\"current_condition\":[{\"temp_C\":\"5\"}],\"weather\":[]}";

        WeatherInfo info = invokeWttrParse(provider, json, "北京");

        assertNotNull(info, "缺 weatherDesc 不应导致解析失败");
        assertNull(info.weatherDesc(), "缺失描述应为空");
        assertEquals(5.0, info.tempC(), 1e-9);
    }

    /**
     * wttr.in：weather 非数组时逐日返回空列表。
     */
    @Test
    void wttrInParseForecastReturnsEmptyForNonArray() throws Exception {
        WttrInWeatherProvider provider = new WttrInWeatherProvider();

        assertTrue(invokeWttrParseForecast(provider, MAPPER.readTree("{\"x\":1}")).isEmpty(),
                "weather 非数组应返回空列表");
    }

    /**
     * 构造 open-meteo 逐小时点。
     *
     * @param time 时间
     * @return 逐小时点
     */
    private static HourlyWeather openMeteoHourly(String time) {
        HourlyWeather hw = new HourlyWeather();
        hw.setTime(time);
        return hw;
    }

    /**
     * 反射调用 open-meteo parseHourly(JsonNode)。
     */
    private static List<HourlyWeather> invokeOpenMeteoParseHourly(OpenMeteoWeatherProvider provider,
                                                                  JsonNode node) throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("parseHourly", JsonNode.class);
        method.setAccessible(true);
        return (List<HourlyWeather>) method.invoke(provider, node);
    }

    /**
     * 反射调用 open-meteo parseDaily(JsonNode)。
     */
    private static List<DailyForecast> invokeOpenMeteoParseDaily(OpenMeteoWeatherProvider provider,
                                                                 JsonNode node) throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("parseDaily", JsonNode.class);
        method.setAccessible(true);
        return (List<DailyForecast>) method.invoke(provider, node);
    }

    /**
     * 反射调用 open-meteo attachHourly(List, List)。
     */
    private static void invokeOpenMeteoAttachHourly(OpenMeteoWeatherProvider provider,
                                                    List<DailyForecast> forecast,
                                                    List<HourlyWeather> hourly) throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("attachHourly",
                List.class, List.class);
        method.setAccessible(true);
        method.invoke(provider, forecast, hourly);
    }

    /**
     * 反射调用 open-meteo describeWmo(int)。
     */
    private static String invokeDescribeWmo(OpenMeteoWeatherProvider provider, int code)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("describeWmo", int.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, code);
    }

    /**
     * 反射调用 open-meteo encode(String)。
     */
    private static String invokeEncode(OpenMeteoWeatherProvider provider, String city)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("encode", String.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, city);
    }

    /**
     * 反射调用 open-meteo text(JsonNode)。
     */
    private static String invokeOpenMeteoText(OpenMeteoWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("text", JsonNode.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, node);
    }

    /**
     * 反射调用 open-meteo num(JsonNode)。
     */
    private static Double invokeOpenMeteoNum(OpenMeteoWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("num", JsonNode.class);
        method.setAccessible(true);
        return (Double) method.invoke(provider, node);
    }

    /**
     * 反射调用 open-meteo intVal(JsonNode)。
     */
    private static Integer invokeOpenMeteoIntVal(OpenMeteoWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = OpenMeteoWeatherProvider.class.getDeclaredMethod("intVal", JsonNode.class);
        method.setAccessible(true);
        return (Integer) method.invoke(provider, node);
    }

    /**
     * 反射调用 wttr.in parse(String, String)。
     */
    private static WeatherInfo invokeWttrParse(WttrInWeatherProvider provider, String json, String city)
            throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("parse",
                String.class, String.class);
        method.setAccessible(true);
        return (WeatherInfo) method.invoke(provider, json, city);
    }

    /**
     * 反射调用 wttr.in parseForecast(JsonNode)。
     */
    private static List<DailyForecast> invokeWttrParseForecast(WttrInWeatherProvider provider,
                                                              JsonNode node) throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("parseForecast", JsonNode.class);
        method.setAccessible(true);
        return (List<DailyForecast>) method.invoke(provider, node);
    }

    /**
     * 反射调用 wttr.in parseHourly(JsonNode, String)。
     */
    private static List<HourlyWeather> invokeWttrParseHourly(WttrInWeatherProvider provider,
                                                             JsonNode node, String date) throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("parseHourly",
                JsonNode.class, String.class);
        method.setAccessible(true);
        return (List<HourlyWeather>) method.invoke(provider, node, date);
    }

    /**
     * 反射调用 wttr.in toIsoTime(String, String)。
     */
    private static String invokeToIsoTime(WttrInWeatherProvider provider, String date, String raw)
            throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("toIsoTime",
                String.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(provider, date, raw);
    }

    /**
     * 反射调用 wttr.in num(JsonNode)。
     */
    private static Double invokeWttrNum(WttrInWeatherProvider provider, JsonNode node) throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("num", JsonNode.class);
        method.setAccessible(true);
        return (Double) method.invoke(provider, node);
    }

    /**
     * 反射调用 wttr.in intVal(JsonNode)。
     */
    private static Integer invokeWttrIntVal(WttrInWeatherProvider provider, JsonNode node)
            throws Exception {
        Method method = WttrInWeatherProvider.class.getDeclaredMethod("intVal", JsonNode.class);
        method.setAccessible(true);
        return (Integer) method.invoke(provider, node);
    }
}
