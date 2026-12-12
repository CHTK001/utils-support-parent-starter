package com.chua.datalake.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JdbcSink} 分表分库门户测试。
 *
 * <p>只从对外入口 {@code write(envelope, config)} 观测：按天/按月/按小时/按数字ID
 * 四种分片键路由到对应物理表并自动补建；未配置分片时保持单表直写；数值分片非整数键拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class JdbcSinkShardPortalTest {

    private JdbcDataSource dataSource;

    @BeforeEach
    void setUp() {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:dl_shard_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            conn.createStatement().execute("DROP ALL OBJECTS");
        }
    }

    /**
     * 按天分片（默认粒度）：行内时间列决定落片，缺列时信封时刻兜底。
     */
    @Test
    void dayShardRoutesByTimeColumnAndEnvelopeFallback() throws Exception {
        JdbcSink sink = new JdbcSink().withDataSource(dataSource).withTable("orders");
        Map<String, Object> cfg = Map.of("shardKey", "DAY", "shardColumn", "ingest_time");

        DataEnvelope byColumn = envelope(Map.of("id", 1, "ingest_time", "2026-12-01T10:00:00"), 0L);
        assertTrue(sink.write(byColumn, cfg));

        DataEnvelope byFallback = envelope(Map.of("id", 2), LocalDateTime.of(2026, 12, 2, 9, 0)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
        assertTrue(sink.write(byFallback, cfg));

        assertEquals(1, count("orders_20261201"));
        assertEquals(1, count("orders_20261202"));
    }

    /**
     * 按月与按小时分片：后缀口径与 ShardKey 一致。
     */
    @Test
    void monthAndHourShardSuffixes() throws Exception {
        JdbcSink sink = new JdbcSink().withDataSource(dataSource).withTable("orders");
        assertTrue(sink.write(envelope(Map.of("id", 1, "ingest_time", "2026-03-05T08:00:00"), 0L),
                Map.of("shardKey", "MONTH", "shardColumn", "ingest_time")));
        assertTrue(sink.write(envelope(Map.of("id", 2, "ingest_time", "2026-03-05T08:30:00"), 0L),
                Map.of("shardKey", "HOUR", "shardColumn", "ingest_time")));

        assertEquals(1, count("orders_202603"));
        assertEquals(1, count("orders_2026030508"));
    }

    /**
     * 按数字ID分片：整数键按 shardSize 落片，非整数拒绝。
     */
    @Test
    void numberShardRoutesByNumericIdAndRejectsNonInteger() throws Exception {
        JdbcSink sink = new JdbcSink().withDataSource(dataSource).withTable("orders");
        Map<String, Object> cfg = Map.of("shardKey", "NUMBER", "shardColumn", "id", "shardSize", 10);

        assertTrue(sink.write(envelope(Map.of("id", 5, "name", "a"), 0L), cfg));
        assertTrue(sink.write(envelope(Map.of("id", 15, "name", "b"), 0L), cfg));
        assertFalse(sink.write(envelope(Map.of("id", "abc", "name", "c"), 0L), cfg));

        assertEquals(1, count("orders_0"));
        assertEquals(1, count("orders_1"));
    }

    /**
     * 未配置分片：保持原单表直写，逻辑表名不变。
     */
    @Test
    void noShardKeepsSingleTable() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            conn.createStatement().execute("CREATE TABLE orders (id BIGINT)");
        }
        JdbcSink sink = new JdbcSink().withDataSource(dataSource).withTable("orders");
        assertTrue(sink.write(envelope(Map.of("id", 1), 0L), Map.of()));
        assertEquals(1, count("orders"));
    }

    private DataEnvelope envelope(Map<String, Object> parsed, long timestamp) {
        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(parsed));
        envelope.setTimestamp(timestamp);
        envelope.setTraceId("shard-test");
        return envelope;
    }

    private int count(String table) throws Exception {
        try (Connection conn = dataSource.getConnection();
             ResultSet rs = conn.createStatement().executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }
}
