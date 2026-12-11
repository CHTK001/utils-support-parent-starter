package com.chua.hbase.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link HBaseSink} 门户测试：用 HBase 客户端替身（只替换外部集群）验证
 * rowkey 推导、列族/列写入与失败语义。
 *
 * <p><b>未实测</b>：本机没有 HBase 集群，真实写入链路未联调。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class HBaseSinkTest {

    /**
     * 正常写入：rowkey 取业务字段，列族与列值按配置写入。
     */
    @Test
    void writeBuildsPutWithRowkeyAndFamily() throws Exception {
        Connection connection = mock(Connection.class);
        Table table = mock(Table.class);
        when(connection.getTable(any(TableName.class))).thenReturn(table);

        HBaseSink sink = new HBaseSink(connection)
                .withTable("datalake_event", "cf")
                .withRowkeyField("id");

        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of(
                "id", "row-1", "level", "ERROR", "count", 3)));
        envelope.setPipelineId("logs");
        envelope.setTopics(Set.of("logs"));

        assertTrue(sink.write(envelope, Map.of()));

        ArgumentCaptor<Put> captor = ArgumentCaptor.forClass(Put.class);
        verify(table).put(captor.capture());
        Put put = captor.getValue();
        assertEquals("row-1", Bytes.toString(put.getRow()), "rowkey 必须取 rowkeyField 的值");
        Map<byte[], java.util.List<Cell>> familyMap = put.getFamilyCellMap();
        assertEquals(1, familyMap.size(), "只应有一个列族");
        byte[] family = familyMap.keySet().iterator().next();
        assertEquals("cf", Bytes.toString(family), "列族必须按配置写入");
        assertTrue(familyMap.get(family).size() >= 3, "三个业务列都应写入，实际 " + familyMap.get(family).size());
    }

    /**
     * rowkey 回落：没有业务字段时用 traceId，再没有用「时间戳-序号」。
     */
    @Test
    void rowkeyFallsBackToTraceIdThenTimestamp() throws Exception {
        Connection connection = mock(Connection.class);
        Table table = mock(Table.class);
        when(connection.getTable(any(TableName.class))).thenReturn(table);
        HBaseSink sink = new HBaseSink(connection).withTable("t", "cf");

        DataEnvelope withTrace = new DataEnvelope(Map.of("a", 1));
        withTrace.setTraceId("trace-abc");
        assertTrue(sink.write(withTrace, Map.of()));

        ArgumentCaptor<Put> captor = ArgumentCaptor.forClass(Put.class);
        verify(table, org.mockito.Mockito.atLeastOnce()).put(captor.capture());
        assertEquals("trace-abc", Bytes.toString(captor.getAllValues().get(0).getRow()),
                "无 rowkeyField 时必须用 traceId");

        DataEnvelope noTrace = new DataEnvelope(Map.of("a", 2));
        noTrace.setTimestamp(1_767_000_000_000L);
        assertTrue(sink.write(noTrace, Map.of()));
        verify(table, org.mockito.Mockito.atLeastOnce()).put(captor.capture());
        String lastRow = Bytes.toString(captor.getAllValues().get(captor.getAllValues().size() - 1).getRow());
        assertTrue(lastRow.startsWith("1767000000000-"), "兜底 rowkey 必须是「时间戳-序号」，实际 " + lastRow);
    }

    /**
     * 空数据与未配置连接：返回 false，不谎报成功。
     */
    @Test
    void emptyDataAndMissingConnectionReturnFalse() {
        HBaseSink sink = new HBaseSink();
        assertFalse(sink.write(null, Map.of()), "空信封必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空业务数据必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of("a", 1)), Map.of()), "未配置连接必须返回 false");
        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
        assertEquals("hbase", sink.type());
    }

    /**
     * 写入异常：返回 false 并留日志，不抛给管线。
     */
    @Test
    void putFailureReturnsFalse() throws Exception {
        Connection connection = mock(Connection.class);
        Table table = mock(Table.class);
        when(connection.getTable(any(TableName.class))).thenReturn(table);
        org.mockito.Mockito.doThrow(new java.io.IOException("region offline")).when(table).put(any(Put.class));

        HBaseSink sink = new HBaseSink(connection).withTable("t", "cf");
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setTraceId("t1");
        assertFalse(sink.write(envelope, Map.of()), "put 抛异常必须返回 false");
    }

    /**
     * config 覆盖表名/列族/rowkeyField。
     */
    @Test
    void configOverridesInstanceSettings() throws Exception {
        Connection connection = mock(Connection.class);
        Table table = mock(Table.class);
        when(connection.getTable(any(TableName.class))).thenReturn(table);
        HBaseSink sink = new HBaseSink(connection).withTable("instance_t", "icf");

        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of("key", "k1", "v", "x")));
        envelope.setPipelineId("p");
        assertTrue(sink.write(envelope, Map.of(
                "table", "cfg_t", "columnFamily", "cfgcf", "rowkeyField", "key")));

        ArgumentCaptor<Put> captor = ArgumentCaptor.forClass(Put.class);
        verify(table).put(captor.capture());
        assertEquals("k1", Bytes.toString(captor.getValue().getRow()), "config.rowkeyField 必须优先");
        byte[] family = captor.getValue().getFamilyCellMap().keySet().iterator().next();
        assertEquals("cfgcf", Bytes.toString(family), "config.columnFamily 必须优先");
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersHbaseSink() throws Exception {
        try (var in = HBaseSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：hbase sink 将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("hbase=com.chua.hbase.support.sink.HBaseSink"),
                    "SPI 索引必须登记 hbase 别名");
        }
    }
}