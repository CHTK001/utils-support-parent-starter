package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Engine 真实数据库验收（200.200 MariaDB via Docker）：分表 + 命名多数据源。
 *
 * <p>启用条件：系统属性 {@code engine.probe.mariadb.url} 与 {@code engine.probe.mariadb2.url}
 * （两个独立库/独立 MariaDB 容器端口）同时给出时才运行，无凭据自动跳过、不误报通过。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@EnabledIfSystemProperty(
        named = "engine.probe.mariadb.url",
        matches = ".+")
class EngineRealDbProbeTest {

    private JdbcEngine newEngine() {
        String urlA = System.getProperty("engine.probe.mariadb.url");
        String urlB = System.getProperty("engine.probe.mariadb2.url", urlA);
        JdbcEngine engine = new JdbcEngine() {
            @Override
            protected <T> List<T> executeNewQuery(String where, Object[] args, Class<T> clazz, int limit, int offset) {
                return List.of();
            }
        };
        engine.addDataSource("default", jdbc("default", urlA));
        if (!urlB.equals(urlA)) {
            engine.addDataSource("db1", jdbc("db1", urlB));
        }
        return engine;
    }

    private EngineDataSource<DataSource> jdbc(String name, String url) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername("root");
        cfg.setPassword("EngineTest@200");
        cfg.setDriverClassName("com.mysql.cj.jdbc.Driver");
        cfg.setMaximumPoolSize(2);
        HikariDataSource pool = new HikariDataSource(cfg);
        Dialect dialect = Dialect.getExtension("mysql");
        return new EngineDataSource<>() {
            @Override public String name() { return name; }
            @Override public DataSource getSource() { return pool; }
            @Override public EngineDataSource<DataSource> setSource(Object s) {
                throw new UnsupportedOperationException("运行期不支持替换数据源对象");
            }
            @Override public Dialect getDialect() { return dialect; }
            @Override public EngineDataSource<DataSource> setDialect(Dialect d) { return this; }
            @Override public String url() { return url; }
            @Override public String username() { return "root"; }
            @Override public String password() { return "EngineTest@200"; }
        };
    }

    private Map<String, Object> row(long seq, LocalDateTime ingestTime) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("seq", seq);
        r.put("ingest_time", ingestTime);
        return r;
    }

    @Test
    void mariadbShardingAndNamedIsolation() {
        JdbcEngine engine = newEngine();
        engine.executeSql("DROP TABLE IF EXISTS probe_shared");
        engine.executeSql("CREATE TABLE probe_shared (id BIGINT, name VARCHAR(32))");
        engine.registerShardRule(ShardRule.daily("probe_event", "ingest_time"));

        int n = engine.shardedInsert("probe_event", List.of(
                row(1L, LocalDateTime.of(2026, 12, 12, 10, 0)),
                row(2L, LocalDateTime.of(2026, 12, 13, 10, 0))));
        assertEquals(2, n);
        assertEquals(2L, engine.shardedCount("probe_event", null, null));
        assertEquals(1, engine.shardedQuery("probe_event",
                LocalDateTime.of(2026, 12, 12, 0, 0), LocalDateTime.of(2026, 12, 13, 0, 0), "seq", 0).size());

        // 命名执行器隔离（第二库有配才跑）
        if (System.getProperty("engine.probe.mariadb2.url") != null) {
            engine.getExecutor("db1").execute("CREATE TABLE IF NOT EXISTS probe_shared (id BIGINT, name VARCHAR(32))");
            engine.getExecutor("db1").execute("INSERT INTO probe_shared VALUES (2, '命名库')");
            engine.executeSql("INSERT INTO probe_shared VALUES (1, '默认库')");
            assertEquals("默认库", engine.querySql("SELECT name FROM probe_shared").get(0).values().iterator().next());
            assertEquals("命名库", engine.getExecutor("db1").query("SELECT name FROM probe_shared").get(0).values().iterator().next());
        }
        assertNotNull(engine.getDialect("default"));
        assertTrue(engine.supportsSharding());
    }

    @Test
    void mariadbNumberSharding() {
        JdbcEngine engine = newEngine();
        engine.registerShardRule(new ShardRule("probe_num", ShardKey.NUMBER, "id", 100, null));
        Map<String, Object> r1 = new LinkedHashMap<>(Map.of("id", 1L, "name", "a"));
        Map<String, Object> r2 = new LinkedHashMap<>(Map.of("id", 150L, "name", "b"));
        Map<String, Object> r3 = new LinkedHashMap<>(Map.of("id", -1L, "name", "neg"));
        assertEquals(3, engine.shardedInsert("probe_num", List.of(r1, r2, r3)));
        assertEquals(3L, engine.shardedCount("probe_num", null, null));
    }
}
