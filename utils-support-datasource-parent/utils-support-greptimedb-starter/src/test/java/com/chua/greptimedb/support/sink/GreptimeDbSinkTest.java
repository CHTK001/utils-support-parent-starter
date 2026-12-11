package com.chua.greptimedb.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.greptimedb.support.client.GreptimeJdbcClient;
import com.chua.greptimedb.support.client.GreptimeJdbcClient.JdbcResult;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GreptimeDbSink} 门户测试：用 JDBC 客户端替身替换外部数据库，
 * 断言 SQL 拼装、列名归一化与失败返回 false 的契约。
 *
 * @author CH
 * @since 4.0.0.51
 */
class GreptimeDbSinkTest {

    /**
     * 记录 SQL 与参数的 JDBC 客户端替身。
     */
    private static final class RecordingClient extends GreptimeJdbcClient {

        private final List<String> sqls = new ArrayList<>();
        private final List<List<Object>> params = new ArrayList<>();
        private RuntimeException failure;
        private int updateResult = 1;

        RecordingClient() {
            super("jdbc:mysql://127.0.0.1:4002/public", null, null);
        }

        @Override
        public synchronized int update(String sql, List<Object> values) {
            sqls.add(sql);
            params.add(values == null ? List.of() : List.copyOf(values));
            if (failure != null) {
                throw failure;
            }
            return updateResult;
        }

        @Override
        public synchronized JdbcResult query(String sql, List<Object> values) throws SQLException {
            return new JdbcResult(List.of(), List.of());
        }
    }

    /**
     * 正常写入：表名取 pipelineId，列名 camelToSnake，嵌套值转 JSON。
     */
    @Test
    void writeBuildsInsertFromEnvelope() {
        RecordingClient client = new RecordingClient();
        GreptimeDbSink sink = new GreptimeDbSink(client);

        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("cpuUtil", 12.5);
        parsed.put("hostName", "node-1");
        parsed.put("_cdc_op", "c");
        parsed.put("payload", Map.of("k", "v"));
        DataEnvelope envelope = new DataEnvelope(parsed);
        envelope.setPipelineId("metric");
        envelope.setTopics(Set.of("metric"));

        assertTrue(sink.write(envelope, Map.of()));
        String sql = client.sqls.get(0);
        assertTrue(sql.startsWith("INSERT INTO metric (cpu_util, host_name, payload)"),
                "列名必须转 snake 且跳过 _cdc_ 列，实际 " + sql);
        assertEquals(3, client.params.get(0).size(), "三个业务列应各绑定一个参数");
        assertEquals(12.5, client.params.get(0).get(0));
        assertEquals("{\"k\":\"v\"}", String.valueOf(client.params.get(0).get(2)),
                "嵌套结构必须按 JSON 文本落列");
    }

    /**
     * 配置优先：table 覆盖 pipelineId。
     */
    @Test
    void configTableOverridesPipelineId() {
        RecordingClient client = new RecordingClient();
        GreptimeDbSink sink = new GreptimeDbSink(client);
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setPipelineId("pipeline-x");

        assertTrue(sink.write(envelope, Map.of("table", "custom_table")));
        assertTrue(client.sqls.get(0).startsWith("INSERT INTO custom_table"),
                "config.table 必须优先，实际 " + client.sqls.get(0));
    }

    /**
     * 空数据与未配置连接：返回 false，不谎报成功。
     */
    @Test
    void emptyDataAndMissingConnectionReturnFalse() {
        GreptimeDbSink sink = new GreptimeDbSink();
        assertFalse(sink.write(null, Map.of()), "空信封必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空业务数据必须返回 false");

        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        assertFalse(sink.write(envelope, Map.of()), "未配置连接必须返回 false");

        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
        assertEquals("greptimedb", sink.type());
    }

    /**
     * 写入失败：返回 false 并留日志，不抛给管线。
     */
    @Test
    void writeFailureReturnsFalse() {
        RecordingClient client = new RecordingClient();
        client.failure = new RuntimeException("表不存在");
        GreptimeDbSink sink = new GreptimeDbSink(client);
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setPipelineId("metric");

        assertFalse(sink.write(envelope, Map.of()), "写入失败必须返回 false 而不是抛出");
    }

    /**
     * 实例级表名：config 与 pipelineId 都缺失时回落实例配置。
     */
    @Test
    void instanceTableIsFallback() {
        RecordingClient client = new RecordingClient();
        GreptimeDbSink sink = new GreptimeDbSink(client).withTable("instance_table");
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));

        assertTrue(sink.write(envelope, Map.of()));
        assertTrue(client.sqls.get(0).startsWith("INSERT INTO instance_table"),
                "实例级表名必须作为回落，实际 " + client.sqls.get(0));
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersGreptimedbSink() throws Exception {
        try (var in = GreptimeDbSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：greptimedb sink 将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("greptimedb=com.chua.greptimedb.support.sink.GreptimeDbSink"),
                    "SPI 索引必须登记 greptimedb 别名");
        }
    }
}