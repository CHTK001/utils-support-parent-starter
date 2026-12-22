package com.chua.travel.sink;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.TimeRawEngine;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回溯 Sink 门户测试：经 {@link TimeRawEngine} 观测写入结果。
 *
 * <p>断言业务结论：CDC 被动采集信封必须落成 {@code db-change}（含前后像、逐列差异与主键指纹），
 * 普通数据湖事件仍按 {@code datalake-event} 落库。</p>
 */
class TravelHistorySinkPortalTest {

    private TimeRawEngine engine() {
        TimeRawEngine engine = ServiceProvider.of(TimeRawEngine.class).getNewExtension("memory");
        assertNotNull(engine, "memory 实现必须可从 SPI 取到");
        return engine;
    }

    @Test
    void cdcEnvelopeIsStoredAsDbChangeWithDiffAndPkHash() {
        TimeRawEngine engine = engine();
        TravelHistorySink sink = new TravelHistorySink().withEngine(engine);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("id", 42);
        before.put("name", "old");
        before.put("amount", 100);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("id", 42);
        after.put("name", "new");
        after.put("amount", 100);
        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("_cdc_op", "u");
        parsed.put("_cdc_db", "shop");
        parsed.put("_cdc_table", "orders");
        parsed.put("_cdc_ts", 1_700_000_000_123L);
        parsed.put("_cdc_key", Map.of("id", 42));
        parsed.put("_cdc_pk", List.of("id"));
        parsed.put("_cdc_position", "mysql-bin.000001:1024");
        parsed.put("_cdc_raw", "{\"op\":\"u\"}");
        parsed.put("before", before);
        parsed.put("after", after);

        DataEnvelope envelope = new DataEnvelope(parsed);
        envelope.setPipelineId("pipe-cdc");
        envelope.setTraceId("trace-cdc");
        envelope.setTopics(Set.of("debezium"));
        envelope.setTimestamp(1_700_000_000_999L);

        assertTrue(sink.write(envelope, Map.of()));

        List<TimeRawRecord> rows = engine.read(TimeRawQuery.ofTable("shop", "orders")).rows();
        assertEquals(1, rows.size(), "CDC 事件必须按库表可查");
        TimeRawRecord row = rows.get(0);
        assertEquals("db-change", row.kind(), "CDC 被动采集事件必须落成 db-change");
        assertEquals("UPDATE", row.op(), "Debezium 的 u 归一为 UPDATE");
        assertEquals("pipe-cdc", row.sourceId());
        assertEquals("shop", row.database());
        assertEquals("orders", row.table());
        assertEquals(RowDiffer.pkHash(after, Set.of("id")), row.pkHash(), "主键指纹必须按 _cdc_pk 计算");
        assertEquals("old", row.before().get("name"));
        assertEquals("new", row.after().get("name"));
        assertTrue(row.changed().containsKey("name"), "name 列必须进入逐列差异");
        assertEquals(1, row.changed().size(), "amount 未变化不应进入差异");
        assertEquals(1_700_000_000_123L, row.eventTime(), "事件时间取 _cdc_ts");
        assertEquals("mysql-bin.000001:1024", row.position(), "位点取 _cdc_position");
        assertEquals("{\"op\":\"u\"}", row.payload(), "原始 CDC JSON 保留在 payload");
        assertEquals("trace-cdc", row.traceId());
        assertEquals("pipe-cdc", row.tags().get("pipelineId"));
        assertEquals("1", row.tags().get("cdc"));
    }

    @Test
    void deleteCdcEnvelopeKeepsBeforeImageAndAllColumnsChanged() {
        TimeRawEngine engine = engine();
        TravelHistorySink sink = new TravelHistorySink().withEngine(engine);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("id", 7);
        before.put("name", "gone");
        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("_cdc_op", "DELETE");
        parsed.put("_cdc_db", "shop");
        parsed.put("_cdc_table", "orders");
        parsed.put("_cdc_key", Map.of("id", 7));
        parsed.put("before", before);
        DataEnvelope envelope = new DataEnvelope(parsed);
        envelope.setPipelineId("pipe-cdc");

        assertTrue(sink.write(envelope, Map.of()));

        TimeRawRecord row = engine.read(TimeRawQuery.ofTable("shop", "orders")).rows().get(0);
        assertEquals("DELETE", row.op());
        assertEquals(2, row.before().size(), "删除必须保留整行前像");
        assertTrue(row.after().isEmpty());
        assertTrue(row.changed().containsKey("id") && row.changed().containsKey("name"),
                "删除的逐列差异覆盖原行全部列");
        assertEquals(RowDiffer.pkHash(before, Set.of("id")), row.pkHash());
    }

    @Test
    void plainDatalakeEnvelopeStaysDatalakeEvent() {
        TimeRawEngine engine = engine();
        TravelHistorySink sink = new TravelHistorySink().withEngine(engine);

        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("orderId", "A-1");
        parsed.put("status", "PAID");
        DataEnvelope envelope = new DataEnvelope(parsed);
        envelope.setPipelineId("pipe-plain");
        envelope.setTraceId("trace-plain");
        envelope.setTopics(Set.of("collect"));
        envelope.setTimestamp(1_700_000_001_000L);

        assertTrue(sink.write(envelope, Map.of()));

        TimeRawRecord row = engine.read(TimeRawQuery.all()).rows().get(0);
        assertEquals("datalake-event", row.kind());
        assertEquals("pipe-plain", row.sourceId());
        assertEquals("", row.op());
        assertTrue(row.payload().contains("\"status\":\"PAID\""), "普通事件 payload 保留业务数据");
        assertEquals(1_700_000_001_000L, row.eventTime());
    }
}
