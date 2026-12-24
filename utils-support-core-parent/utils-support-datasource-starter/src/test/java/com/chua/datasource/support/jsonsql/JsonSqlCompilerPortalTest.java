package com.chua.datasource.support.jsonsql;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.datasource.support.engine.JdbcEngine;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.annotation.TableName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JSON→SQL 编译门户测试（MyBatis 注解映射 + H2 真实执行闭环）。
 *
 * <p>每个测试方法经 {@link JsonSqlCompiler#compile} 门户进入，断言生成的参数化 SQL、
 * 绑定参数顺序，以及真实 JDBC 执行后的业务状态与拒绝语义。</p>
 */
class JsonSqlCompilerPortalTest {

    /** MyBatis 风格注解实体（复用 JdbcEntityMappingTest 同形状）。 */
    @TableName("weather_station")
    public static class Station {
        @com.baomidou.mybatisplus.annotation.TableId("station_id")
        private Integer id;
        @com.baomidou.mybatisplus.annotation.TableField("city_label")
        private String city;
        @com.baomidou.mybatisplus.annotation.TableField("temp_c")
        private Integer temp;
        @com.baomidou.mybatisplus.annotation.TableField(exist = false)
        private String memo;

        public Integer getId() {
            return id;
        }

        public void setId(Integer id) {
            this.id = id;
        }

        public String getCity() {
            return city;
        }

        public void setCity(String city) {
            this.city = city;
        }

        public Integer getTemp() {
            return temp;
        }

        public void setTemp(Integer temp) {
            this.temp = temp;
        }
    }

    /** 值列表断言忽略具体实现类型（SqlInvocation 防御性拷贝）。 */
    private static void assertParams(List<?> expected, List<?> actual) {
        assertEquals(expected.size(), actual.size(), "参数个数");
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(String.valueOf(expected.get(i)), String.valueOf(actual.get(i)), "参数[" + i + "]");
        }
    }

    private JsonSqlMapping mapping;
    private HikariDataSource pool;
    private Engine engine;

    @BeforeEach
    void setUp() {
        mapping = EntityJsonSqlMapping.of(Station.class);
        String url = "jdbc:h2:mem:jsonsql" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setDriverClassName("org.h2.Driver");
        cfg.setMaximumPoolSize(2);
        pool = new HikariDataSource(cfg);
        EngineDataSource<javax.sql.DataSource> dataSource = new EngineDataSource<>() {
            @Override
            public String name() {
                return "default";
            }

            @Override
            public javax.sql.DataSource getSource() {
                return pool;
            }

            @Override
            public EngineDataSource<javax.sql.DataSource> setSource(Object source) {
                throw new UnsupportedOperationException("运行期不支持替换数据源对象");
            }

            @Override
            public Dialect getDialect() {
                return Dialect.getExtension("h2");
            }

            @Override
            public EngineDataSource<javax.sql.DataSource> setDialect(Dialect d) {
                return this;
            }

            @Override
            public String url() {
                return url;
            }

            @Override
            public String username() {
                return "sa";
            }

            @Override
            public String password() {
                return "";
            }
        };
        engine = new JdbcEngine() {
            @Override
            protected <T> List<T> executeNewQuery(String where, Object[] params, Class<T> clazz, int limit, int offset) {
                return List.of();
            }
        };
        engine.addDataSource("default", dataSource);
        engine.setDefaultDataSourceName("default");
    }

    @Test
    void selectMapsMyBatisAnnotationsAndBindsValuesInSqlOrder() {
        JsonSqlPlan valid = JsonSqlCompiler.compile("""
                {"Station[]":{"id":[1,2],"city":"%Tom%","temp":"[18 TO 60]",
                "@":{"column":["id","city"],"order":"-id,+city","count":20,"page":1}}}
                """, mapping, JsonSqlOperation.SELECT);
        assertEquals("SELECT t0.station_id, t0.city_label FROM weather_station t0 WHERE "
                + "t0.station_id IN (?, ?) AND t0.city_label LIKE ? AND "
                + "(t0.temp_c >= ? AND t0.temp_c <= ?) ORDER BY t0.station_id DESC, t0.city_label ASC LIMIT ? OFFSET ?",
                valid.invocation().sql());
        assertParams(List.of(1, 2, "%Tom%", "18", "60", 20, 1), valid.invocation().parameters());
    }

    @Test
    void selectExecutesAgainstH2AndReturnsOnlyMatchingRows() throws Exception {
        engine.executeSql("CREATE TABLE weather_station (station_id INT PRIMARY KEY, city_label VARCHAR(32), temp_c INT)");
        engine.executeSql("INSERT INTO weather_station VALUES (1,'Tom',20),(2,'Tommy',30),(3,'Alice',40)");
        JsonSqlPlan plan = JsonSqlCompiler.compile("""
                {"Station[]":{"city":"Tom%","temp":"[18 TO 35]","@":{"column":["id","city"],"order":"-id"}}}
                """, mapping, JsonSqlOperation.SELECT);
        Object result = engine.invoke(plan.invocation());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result;
        assertEquals(2, rows.size());
        assertEquals(2, ((Number) rows.get(0).get("STATION_ID")).intValue());
        assertEquals(1, ((Number) rows.get(1).get("STATION_ID")).intValue());
    }

    @Test
    void insertUpdateDeleteRoundTripChangesRealRows() throws Exception {
        JsonSqlPlan insert = JsonSqlCompiler.compile("""
                {"Station":{"@":{},"id":1,"city":"Tom","temp":20}}
                """, mapping, JsonSqlOperation.INSERT);
        assertEquals("INSERT INTO weather_station (station_id, city_label, temp_c) VALUES (?, ?, ?)",
                insert.invocation().sql());
        assertParams(List.of(1, "Tom", 20), insert.invocation().parameters());

        JsonSqlPlan update = JsonSqlCompiler.compile("""
                {"Station":{"id":1,"city":"Tommy"}}
                """, mapping, JsonSqlOperation.UPDATE);
        assertEquals("UPDATE weather_station t0 SET city_label = ? WHERE t0.station_id = ?",
                update.invocation().sql());
        assertParams(List.of("Tommy", 1), update.invocation().parameters());

        JsonSqlPlan delete = JsonSqlCompiler.compile("""
                {"Station":{"id":1}}
                """, mapping, JsonSqlOperation.DELETE);
        assertEquals("DELETE FROM weather_station t0 WHERE t0.station_id = ?", delete.invocation().sql());
        assertParams(List.of(1), delete.invocation().parameters());

        engine.executeSql("CREATE TABLE weather_station (station_id INT PRIMARY KEY, city_label VARCHAR(32), temp_c INT)");
        engine.invoke(insert.invocation());
        engine.invoke(update.invocation());
        JsonSqlPlan check = JsonSqlCompiler.compile("""
                {"Station[]":{"city":"Tommy","@":{"column":["id","city"]}}}
                """, mapping, JsonSqlOperation.SELECT);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> before = (List<Map<String, Object>>) engine.invoke(check.invocation());
        assertEquals(1, before.size());
        engine.invoke(delete.invocation());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> after = (List<Map<String, Object>>) engine.invoke(check.invocation());
        assertEquals(0, after.size());
    }

    @Test
    void joinUsesSameObjectShapeAndSymbolMapping() {
        JsonSqlPlan plan = JsonSqlCompiler.compile("""
                {"Station[]":{"@":{"column":["id","city"],"join":[{"Station>":{"id":"$ref:Station.id"}}]}}}
                """, mapping, JsonSqlOperation.SELECT);
        assertTrue(plan.invocation().sql().contains("LEFT JOIN weather_station t1 ON t1.station_id = t0.station_id"),
                plan.invocation().sql());
    }

    @Test
    void subqueryAndExistsReuseSameTableObjectShape() {
        JsonSqlPlan plan = JsonSqlCompiler.compile("""
                {"Station[]":{"id":{"$query":{"Station":{"temp>":20,"@":{"column":["id"]}}}},
                "@":{"exists":[{"Station":{"id":"$ref:Station.id"}}]}}}
                """, mapping, JsonSqlOperation.SELECT);
        String sql = plan.invocation().sql();
        assertTrue(sql.contains("t0.station_id IN (SELECT t1.station_id FROM weather_station t1 WHERE t1.temp_c > ?)"), sql);
        assertTrue(sql.contains("EXISTS (SELECT 1 FROM weather_station t2 WHERE t2.station_id = t0.station_id)"), sql);
        assertParams(List.of(20), plan.invocation().parameters());
    }

    @Test
    void rejectsBusinessInternalFieldsAndUnsafeIdentifiers() {
        assertThrows(JsonSqlException.class, () -> JsonSqlCompiler.compile("""
                {"Station[]":{"@":{"action":"delete","where":{"id":1}}}}
                """, mapping, JsonSqlOperation.SELECT));
        assertThrows(JsonSqlException.class, () -> JsonSqlCompiler.compile("""
                {"Station[]":{"@":{"column":["id; DROP TABLE weather_station"]}}}
                """, mapping, JsonSqlOperation.SELECT));
        assertThrows(JsonSqlException.class, () -> JsonSqlCompiler.compile("""
                {"Station[]":{"@":{"column":["unregistered_column"]}}}
                """, mapping, JsonSqlOperation.SELECT));
        assertThrows(JsonSqlException.class, () -> JsonSqlCompiler.compile("""
                {"Station":{}}
                """, mapping, JsonSqlOperation.DELETE));
    }

    @Test
    void spiResolvesEntityMapping() {
        JsonSqlMapping spi = ServiceProvider.of(JsonSqlMapping.class).getExtension("entity");
        assertTrue(spi instanceof EntityJsonSqlMapping);
        assertTrue(spi.register(Station.class).table("Station") != null);
    }
}
