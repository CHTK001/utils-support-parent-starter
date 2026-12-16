package com.chua.http.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HttpEngine} 的天气预报示例：把「远端天气服务」当作 SQL-over-HTTP 数据源，用正常 SQL 取预报。
 *
 * <p>真实链路：本机 {@link HttpTestGateway}（JDK HttpServer）承接协议、H2 内存库执行真实 SQL，
 * 不 mock 产品逻辑、不访问外网。数据集模拟某天气服务发布的未来两天预报。</p>
 *
 * <pre>
 * forecast(city, forecast_day, temp_c, weather)
 *   上海 2026-12-16 12 多云 / 上海 2026-12-17  9 小雨
 *   杭州 2026-12-16 15 晴
 *   北京 2026-12-16 -3 晴 / 北京 2026-12-17 -6 小雪
 * </pre>
 *
 * <p>列名用 {@code forecast_day} 而不是 {@code day}：{@code DAY} 在 H2 是保留字
 * （日期时间单位），建表会直接语法错误。</p>
 */
class HttpEngineWeatherTest {

    private static final String DDL =
            "CREATE TABLE forecast (city VARCHAR(32), forecast_day VARCHAR(16), temp_c INT, weather VARCHAR(16))";

    private static final String[] SEED = {
            "INSERT INTO forecast VALUES ('上海', '2026-12-16', 12, '多云')",
            "INSERT INTO forecast VALUES ('上海', '2026-12-17', 9, '小雨')",
            "INSERT INTO forecast VALUES ('杭州', '2026-12-16', 15, '晴')",
            "INSERT INTO forecast VALUES ('北京', '2026-12-16', -3, '晴')",
            "INSERT INTO forecast VALUES ('北京', '2026-12-17', -6, '小雪')",
    };

    private HttpTestGateway gateway;
    private HttpEngine engine;

    @BeforeEach
    void setUp() throws Exception {
        gateway = new HttpTestGateway("jdbc:h2:mem:weather" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        gateway.initSchema(DDL);
        for (String sql : SEED) {
            gateway.initSchema(sql);
        }
        engine = (HttpEngine) ServiceProvider.of(Engine.class).getNewExtension("http");
        assertNotNull(engine, "http 引擎未注册（SPI 名 http）");
        engine.addDataSource("default", gateway.baseUrl() + "/weather");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (gateway != null) {
            gateway.close();
        }
    }

    private static Object cell(Map<String, Object> row, String column) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(column)) {
                return e.getValue();
            }
        }
        throw new AssertionError("列不存在: " + column + "，实际列=" + row.keySet());
    }

    private static int intCell(Map<String, Object> row, String column) {
        return ((Number) cell(row, column)).intValue();
    }

    @Test
    void forecastForCityInDayOrder() {
        List<Map<String, Object>> rows = engine.querySql(
                "select city, forecast_day, temp_c, weather from forecast where city = ? order by forecast_day", "上海");

        assertEquals(2, rows.size(), "上海应返回两天的预报");
        assertEquals(4, rows.get(0).size(), "四列全部返回: " + rows.get(0).keySet());
        assertEquals("上海", cell(rows.get(0), "city"));
        assertEquals("2026-12-16", cell(rows.get(0), "forecast_day"), "按天升序，首行是第一天");
        assertEquals(12, intCell(rows.get(0), "temp_c"));
        assertEquals("多云", cell(rows.get(0), "weather"));
        assertEquals("2026-12-17", cell(rows.get(1), "forecast_day"));
        assertEquals(9, intCell(rows.get(1), "temp_c"), "第二天降温");
        assertEquals("小雨", cell(rows.get(1), "weather"));
    }

    @Test
    void coldestCityOnGivenDay() {
        List<Map<String, Object>> rows = engine.querySql(
                "select city, temp_c from forecast where forecast_day = ? order by temp_c asc limit 1", "2026-12-16");

        assertEquals(1, rows.size());
        assertEquals("北京", cell(rows.get(0), "city"), "当天最冷的是北京");
        assertEquals(-3, intCell(rows.get(0), "temp_c"));
    }

    @Test
    void countFreezingDaysThroughEngineCount() {
        long freezing = engine.count("select count(*) from forecast where temp_c < ?", 0);
        assertEquals(2L, freezing, "零度以下共两天（北京 -3 / -6）");
    }

    @Test
    void forecastWithLikeAndRangeFilters() {
        List<Map<String, Object>> rainy = engine.querySql(
                "select city, weather from forecast where weather like ? order by city", "%雨%");
        assertEquals(1, rainy.size(), "只有上海第二天是小雨");
        assertEquals("上海", cell(rainy.get(0), "city"));

        List<Map<String, Object>> mild = engine.querySql(
                "select city, forecast_day, temp_c from forecast where temp_c between ? and ? order by temp_c desc", 9, 13);
        assertEquals(2, mild.size(), "9~13 度命中上海两天");
        assertEquals(12, intCell(mild.get(0), "temp_c"), "按温度降序首行 12 度");
        assertTrue(intCell(mild.get(1), "temp_c") == 9);
    }
}
