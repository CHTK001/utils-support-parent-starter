package com.chua.tdengine.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TDengine 门户测试：SPI 注册、方言配置与连接串拼接。
 *
 * <p>本机没有 TDengine 实例：只验证不需要连库的确定性行为（SPI 可达、方言属性、
 * URL 拼接与参数校验）。<b>真实建连与查询属未实测</b>；驱动也不在本模块声明，
 * 由部署侧提供。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TdengineEngineTest {

    /**
     * SPI 索引可达：Engine.create("tdengine") 必须拿到本实现。
     */
    @Test
    void spiResolvesTdengineEngine() {
        Engine engine = Engine.create("tdengine");
        assertNotNull(engine, "Engine.create(\"tdengine\") 必须能解析到 TdengineEngine");
        assertEquals("TdengineEngine", engine.getClass().getSimpleName());
        engine.close();
    }

    /**
     * 方言：反引号、LIMIT 分页、无通用 upsert。
     */
    @Test
    void dialectLoadsFromEnv() {
        Dialect dialect = Dialect.require("tdengine");
        assertEquals("tdengine", dialect.protocol());
        assertEquals("`user_name`", dialect.quote("user_name"), "TDengine 标识符必须用反引号");
        assertTrue(dialect.supportsLimit(), "TDengine 支持 LIMIT/OFFSET");
        assertFalse(dialect.supportsUpsert(), "时序库没有通用 upsert 模板");
    }

    /**
     * 连接串：REST 默认 6041，端口可覆盖；数据源 URL 与拼接结果一致。
     */
    @Test
    void addDataSourceBuildsRestUrl() {
        TdengineEngine engine = new TdengineEngine();
        engine.addDataSource("default", "127.0.0.1", 0, "monitor", "root", "taosdata");
        var ds = engine.getDataSource("default");
        assertNotNull(ds, "数据源必须已登记");
        assertEquals("jdbc:TAOS-RS://127.0.0.1:6041/monitor", ds.url(),
                "端口传 0 时必须回落 REST 默认 6041");

        engine.addDataSource("custom", "127.0.0.1", 6600, "monitor", "root", "taosdata");
        assertEquals("jdbc:TAOS-RS://127.0.0.1:6600/monitor",
                engine.getDataSource("custom").url(), "显式端口必须生效");
        engine.close();
    }

    /**
     * 参数校验：空 URL 与非 TAOS 前缀必须显式拒绝。
     */
    @Test
    void addDataSourceRejectsInvalidUrl() {
        TdengineEngine engine = new TdengineEngine();
        assertThrows(IllegalArgumentException.class,
                () -> engine.addDataSource("bad", " ", "u", "p"));
        assertThrows(IllegalArgumentException.class,
                () -> engine.addDataSource("bad", "jdbc:mysql://127.0.0.1:3306/db", "u", "p"),
                "非 TDengine 连接串必须拒绝");
        engine.close();
    }

    /**
     * 驱动前缀识别：REST 与 native 两种写法都要映射到对应驱动类。
     */
    @Test
    void driverPrefixRecognized() {
        assertEquals("com.taosdata.jdbc.rs.RestfulDriver",
                com.chua.datasource.support.url.JdbcDriverUtils.resolveDriverClass(
                        "jdbc:TAOS-RS://127.0.0.1:6041/monitor"));
        assertEquals("com.taosdata.jdbc.TSDBDriver",
                com.chua.datasource.support.url.JdbcDriverUtils.resolveDriverClass(
                        "jdbc:TAOS://127.0.0.1:6030/monitor"));
    }
}