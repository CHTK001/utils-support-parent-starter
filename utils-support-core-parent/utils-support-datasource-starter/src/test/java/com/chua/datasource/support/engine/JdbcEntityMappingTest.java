package com.chua.datasource.support.engine;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.chua.common.support.annotation.ColumnIgnore;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * JDBC 通道的注解驱动对象映射：与 HTTP 通道共用 {@link EntityFieldMapper}。
 *
 * <p>HTTP 侧的同构用例见 `utils-support-http-starter` 的 `HttpEntityMappingTest`；
 * 本类证明「JDBC 也吃到同一套注解」，两条链路不会各修各的。</p>
 *
 * <ul>
 *   <li>{@code @TableName("weather_station")}：表名不靠类名推导；</li>
 *   <li>{@code @TableId("station_id")} / {@code @TableField("city_label")}：字段名与列名不同；</li>
 *   <li>{@code @TableField(exist = false)} / {@code @ColumnIgnore}：既不读也不写。</li>
 * </ul>
 *
 * 真实链路：H2 内存库 + Hikari 连接池 + 真实 JDBC 通道，不 mock 产品逻辑。
 */
class JdbcEntityMappingTest {

    private static final String DDL =
            "CREATE TABLE weather_station (station_id INT PRIMARY KEY, city_label VARCHAR(32), temp_c INT)";

    /** 注解实体：与 HttpEntityMappingTest 的同名实体保持同一形状。 */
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
        /** utils 自有忽略注解。 */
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

    private HikariDataSource pool;
    private JdbcEngine engine;

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:jdbcannot" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setDriverClassName("org.h2.Driver");
        cfg.setMaximumPoolSize(2);
        pool = new HikariDataSource(cfg);

        Dialect dialect = Dialect.getExtension("h2");
        EngineDataSource<DataSource> dataSource = new EngineDataSource<>() {
            @Override
            public String name() {
                return "default";
            }

            @Override
            public DataSource getSource() {
                return pool;
            }

            @Override
            public EngineDataSource<DataSource> setSource(Object source) {
                throw new UnsupportedOperationException("运行期不支持替换数据源对象");
            }

            @Override
            public Dialect getDialect() {
                return dialect;
            }

            @Override
            public EngineDataSource<DataSource> setDialect(Dialect d) {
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
        engine.executeSql(DDL);
        engine.executeSql("INSERT INTO weather_station VALUES (1, 'SH', 12)");
        engine.executeSql("INSERT INTO weather_station VALUES (2, 'BJ', -3)");
    }

    @AfterEach
    void tearDown() {
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    void tableNameComesFromAnnotation() {
        assertEquals("weather_station", AbstractEngine.resolveTableName(Station.class),
                "@TableName 优先于类名推导（Station 推导结果本应是 station）");
    }

    @Test
    void selectMapsAnnotatedColumns() {
        List<Station> rows = engine.querySql("select * from weather_station order by station_id", Station.class);

        assertEquals(2, rows.size());
        assertEquals(1, rows.get(0).getId(), "@TableId(\"station_id\") 映射主键列");
        assertEquals("SH", rows.get(0).getCity(), "@TableField(\"city_label\") 映射到字段 city");
        assertEquals(12, rows.get(0).getTemp());
        assertEquals("BJ", rows.get(1).getCity());
        assertEquals(-3, rows.get(1).getTemp());
    }

    @Test
    void insertWritesAnnotatedColumns() {
        Station station = new Station();
        station.setId(3);
        station.setCity("GZ");
        station.setTemp(20);
        // 被排除的字段即使有值也不能出现在 INSERT 里（表里没有 memo / internal 列，出现即 SQL 失败）
        station.setMemo("should-not-be-inserted");
        station.setInternal("should-not-be-inserted");

        int affected = engine.insert(Station.class, station);
        assertEquals(1, affected);

        List<Station> rows = engine.querySql(
                "select * from weather_station where station_id = ?", Station.class, 3);
        assertEquals(1, rows.size());
        assertEquals("GZ", rows.get(0).getCity(), "写进 city_label 的值必须能按注解映射读回");
        assertEquals(20, rows.get(0).getTemp());
    }

    @Test
    void ignoredFieldsAreNeverBound() {
        List<Station> rows = engine.querySql(
                "select station_id, city_label, temp_c, city_label as memo, city_label as internal "
                        + "from weather_station where station_id = 1", Station.class);

        assertEquals(1, rows.size());
        assertEquals("SH", rows.get(0).getCity());
        assertNull(rows.get(0).getMemo(), "@TableField(exist=false) 的字段不能被绑定");
        assertNull(rows.get(0).getInternal(), "@ColumnIgnore 的字段不能被绑定");
    }

    @Test
    void entityRowUsesAnnotatedColumnNames() {
        Station station = new Station();
        station.setId(9);
        station.setCity("SZ");

        var row = engine.entityRow(station);
        assertNotNull(row.get("station_id"), "INSERT 列名必须是注解列 station_id，不是字段名 id");
        assertNotNull(row.get("city_label"), "INSERT 列名必须是注解列 city_label，不是字段名 city");
        assertFalse(row.containsKey("memo"), "exist=false 的字段不得进列集合");
        assertFalse(row.containsKey("internal"), "@ColumnIgnore 的字段不得进列集合");
    }
}
