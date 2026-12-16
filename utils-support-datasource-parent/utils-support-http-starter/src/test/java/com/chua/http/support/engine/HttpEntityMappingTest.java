package com.chua.http.support.engine;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.chua.common.support.annotation.ColumnIgnore;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.engine.AbstractEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link HttpEngine} 的注解驱动对象映射：与 JDBC 链路共用
 * {@code EntityFieldMapper}，支持 MyBatis-Plus 那套注解。
 *
 * <ul>
 *   <li>{@code @TableName("weather_station")} → 表名不再由类名推导；</li>
 *   <li>{@code @TableId("station_id")} / {@code @TableField("city_label")} → 字段名与列名可以完全不同；</li>
 *   <li>{@code @TableField(exist = false)} 与 utils {@code @ColumnIgnore} → 既不读也不写。</li>
 * </ul>
 *
 * <p>真实链路：本机 {@link HttpTestGateway}（JDK HttpServer + H2），SQL 真的走 HTTP 到网关再落到 H2，
 * 不 mock 产品逻辑。</p>
 */
class HttpEntityMappingTest {

    private static final String DDL =
            "CREATE TABLE weather_station (station_id INT PRIMARY KEY, city_label VARCHAR(32), temp_c INT)";

    /** 注解实体：表名、列名、排除字段全部靠注解表达。 */
    @TableName("weather_station")
    public static class Station {
        @TableId("station_id")
        private Integer id;
        /** 列名 city_label，字段名 city——只有注解能对上。 */
        @TableField("city_label")
        private String city;
        @TableField("temp_c")
        private Integer temp;
        /** 非数据库字段：读时不绑定、写时不参与。 */
        @TableField(exist = false)
        private String memo;
        /** utils 自有忽略注解：与 exist=false 同语义。 */
        @ColumnIgnore
        private String internal;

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

        public String getMemo() {
            return memo;
        }

        public void setMemo(String memo) {
            this.memo = memo;
        }

        public String getInternal() {
            return internal;
        }

        public void setInternal(String internal) {
            this.internal = internal;
        }
    }

    /** 无注解实体：验证引入注解后，旧的名称匹配口径没有被放弃。 */
    public static class PlainRow {
        private Integer id;
        private String city;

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
    }

    private HttpTestGateway gateway;
    private HttpEngine engine;

    @BeforeEach
    void setUp() throws Exception {
        gateway = new HttpTestGateway("jdbc:h2:mem:annot" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        gateway.initSchema(DDL);
        gateway.initSchema("INSERT INTO weather_station VALUES (1, 'SH', 12)");
        gateway.initSchema("INSERT INTO weather_station VALUES (2, 'BJ', -3)");
        engine = (HttpEngine) ServiceProvider.of(Engine.class).getNewExtension("http");
        assertNotNull(engine, "http 引擎未注册（SPI 名 http）");
        engine.addDataSource("default", gateway.baseUrl() + "/annot");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (gateway != null) {
            gateway.close();
        }
    }

    @Test
    void tableNameComesFromAnnotation() {
        assertEquals("weather_station", AbstractEngine.resolveTableName(Station.class),
                "@TableName 优先于类名推导（Station 推导结果本应是 station）");
    }

    @Test
    void queryMapsAnnotatedColumns() {
        List<Station> rows = engine.querySql("select * from weather_station order by station_id", Station.class);

        assertEquals(2, rows.size());
        assertEquals(1, rows.get(0).getId(), "@TableId(\"station_id\") 映射主键列");
        assertEquals("SH", rows.get(0).getCity(), "@TableField(\"city_label\") 映射到字段 city");
        assertEquals(12, rows.get(0).getTemp(), "@TableField(\"temp_c\") 映射温度列");
        assertEquals("BJ", rows.get(1).getCity());
        assertEquals(-3, rows.get(1).getTemp());
    }

    @Test
    void insertUsesAnnotatedTableAndColumns() {
        Station station = new Station();
        station.setId(3);
        station.setCity("GZ");
        station.setTemp(20);
        // 被排除的字段即使有值也不应出现在 INSERT 里（表里没有 memo / internal 列，出现即 SQL 失败）
        station.setMemo("should-not-be-inserted");
        station.setInternal("should-not-be-inserted");

        int affected = engine.insert(Station.class, station);
        assertEquals(1, affected, "插入应命中一行");

        List<Station> rows = engine.querySql(
                "select * from weather_station where station_id = ?", Station.class, 3);
        assertEquals(1, rows.size());
        assertEquals("GZ", rows.get(0).getCity(), "写进 city_label 的值必须能按注解映射读回");
        assertEquals(20, rows.get(0).getTemp());
    }

    @Test
    void ignoredFieldsAreNeverBound() {
        // 故意把被排除字段的列名也查出来：若忽略规则失效，它们会被写进 memo / internal
        List<Station> rows = engine.querySql(
                "select station_id, city_label, temp_c, city_label as memo, city_label as internal "
                        + "from weather_station where station_id = 1", Station.class);

        assertEquals(1, rows.size());
        assertEquals("SH", rows.get(0).getCity());
        assertNull(rows.get(0).getMemo(), "@TableField(exist=false) 的字段不能被绑定");
        assertNull(rows.get(0).getInternal(), "@ColumnIgnore 的字段不能被绑定");
    }

    @Test
    void fallbackNameMatchingStillWorksForUnannotatedEntity() {
        // 没有注解的实体仍走四层名称匹配（与 JDBC 同口径，引入注解不改变旧行为）
        List<PlainRow> rows = engine.querySql(
                "select station_id as id, city_label as city from weather_station order by station_id",
                PlainRow.class);
        assertEquals(2, rows.size());
        assertEquals(1, rows.get(0).getId(), "小写别名 id 命中字段 id");
        assertEquals("SH", rows.get(0).getCity(), "别名 city 命中字段 city（无注解实体走名称匹配）");
    }
}
