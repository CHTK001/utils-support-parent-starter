package com.chua.common.support.task.lazy;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TaskPortal}/{@link LazyTask} 门户测试：围绕门户与任务对象的公开方法验证 Lazy 聚合功能。
 *
 * <p>门户入口：{@link TaskPortal}（{@code aggregate}/{@code lazy}/{@code plugins}）、
 * {@link LazyTask}（{@code add}/{@code peek}/{@code flush}/{@code pending}/{@code stats}/{@code close}）、
 * {@link LazyEventPlugin} 与 {@link LazyDataConverter} SPI 插件。</p>
 * <p>业务结论：短时间突发事件按 id + event + 幂等键去重并按事件时间/到达顺序输出；
 * 车闸/门禁/自定义 SPI 插件与 map/json/bean 转换器真实生效；窗口 peek/flush/stats/close、
 * 自动窗口回调与 maxRecords 轮转不丢记录。</p>
 * <p>替身边界：无外部依赖、无 mock、无测试专用插件；全部走仓库内置车闸/门禁插件与 map/json/bean 转换器及真实输入。</p>
 * <p>验证命令：{@code mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-core-parent/utils-support-common-starter
 * test -Dtest=LazyTaskPortalTest -Dmaven.test.skip=false -DskipTests=false}。</p>
 */
class LazyTaskPortalTest {

    /**
     * 车闸突发数据：Map / JSON 文本 / Bean 三种输入经转换器与车闸插件规范化为标准记录，
     * 同一 id+event+幂等键只保留首条，同 id+event 不同幂等键保留多条，按事件时间升序、同时间按到达顺序输出。
     */
    @Test
    void taskPortalAggregateDeduplicatesAndOrdersBarrierGateBurst() {
        List<Object> raws = new ArrayList<>();
        raws.add(raw("plateNo", "粤B12345", "eventType", "通过",
                "passTime", "2026-12-24 10:00:02", "externalId", "a3", "gateId", "G1"));
        raws.add("{\"plateNo\":\"粤B12345\",\"eventType\":\"识别\",\"passTime\":\"2026-12-24 10:00:00\","
                + "\"externalId\":\"a1\",\"gateId\":\"G1\"}");
        raws.add(raw("plateNo", "粤B67890", "direction", "in",
                "passTime", "2026-12-24 10:00:01", "externalId", "b1", "gateId", "G2"));
        raws.add(raw("plateNo", "粤B12345", "eventType", "抬杆",
                "passTime", "2026-12-24 10:00:01", "externalId", "a2", "gateId", "G1"));
        raws.add(raw("plateNo", "粤B12345", "eventType", "抬杆",
                "passTime", "2026-12-24 10:00:01", "externalId", "a2", "gateId", "G1"));
        raws.add(new BarrierPush("粤B12345", "G1", "识别", "2026-12-24 10:00:03", "a4"));

        List<LazyRecord> records = TaskPortal.aggregate("barrier-gate", raws);

        assertEquals(List.of("a1", "b1", "a2", "a3", "a4"),
                records.stream().map(LazyRecord::idempotencyKey).toList(),
                "应按事件时间升序、同时间按到达顺序输出且同一幂等键去重");
        assertEquals(List.of("识别", "pass_in", "抬杆", "通过", "识别"),
                records.stream().map(LazyRecord::event).toList());
        assertEquals(List.of("粤B12345", "粤B67890", "粤B12345", "粤B12345", "粤B12345"),
                records.stream().map(LazyRecord::id).toList());
        assertEquals("G2", records.get(1).source());
        assertEquals("G1", records.get(2).source());
        long expectedFirst = java.time.LocalDateTime.parse("2026-12-24T10:00:00")
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        assertEquals(expectedFirst, records.get(0).timestamp());
        assertEquals("粤B12345", records.get(0).attributeString("plateNo"));
    }

    /**
     * 门禁事件：eventType 归一化为 event；未提供 externalId 时相同包体按字段摘要幂等去重；
     * 不同 eventType 保留多条；eventType 缺失时按 direction 派生 access_in/access_out。
     */
    @Test
    void taskPortalAggregateAccessControlDedupesDigestAndDerivesEventFromDirection() {
        Map<String, Object> first = raw("cardNo", "C001", "doorId", "D1",
                "eventType", "刷卡开门", "occurredAt", "2026-12-24 09:00:00");
        Map<String, Object> duplicate = raw("cardNo", "C001", "doorId", "D1",
                "eventType", "刷卡开门", "occurredAt", "2026-12-24 09:00:00");
        Map<String, Object> second = raw("cardNo", "C001", "doorId", "D1",
                "eventType", "出门按钮", "occurredAt", "2026-12-24 09:00:05");
        Map<String, Object> third = raw("cardNo", "C001", "doorId", "D1",
                "eventType", "刷卡开门", "occurredAt", "2026-12-24 09:00:09", "externalId", "e9");
        Map<String, Object> derived = raw("cardNo", "C002", "doorId", "D2", "direction", "in",
                "occurredAt", "2026-12-24T09:10:00", "externalId", "x1");

        List<LazyRecord> records = TaskPortal.aggregate("access-control",
                first, duplicate, second, third, derived);

        assertEquals(4, records.size());
        assertEquals(List.of("刷卡开门", "出门按钮", "刷卡开门", "access_in"),
                records.stream().map(LazyRecord::event).toList());
        assertEquals(List.of("C001", "C001", "C001", "C002"),
                records.stream().map(LazyRecord::id).toList());
        assertEquals(List.of("D1", "D1", "D1", "D2"),
                records.stream().map(LazyRecord::source).toList());
        assertEquals("e9", records.get(2).idempotencyKey());
    }

    /**
     * 自动路由：TaskPortal.lazy() 不指定插件时按标准数据特征命中门禁/车闸插件，输出各自标准记录。
     */
    @Test
    void lazyTaskAutoRoutesEventsToMatchingPlugin() {
        Object barrier = raw("plateNo", "粤B00001", "direction", "out",
                "passTime", "2026-12-24 11:00:01", "externalId", "x1");
        Object access = raw("cardNo", "C100", "eventType", "open",
                "occurredAt", "2026-12-24 11:00:00", "externalId", "x2");
        try (LazyTask task = TaskPortal.lazy().taskId("auto-1").open()) {
            task.add(barrier);
            task.add(access);
            List<LazyRecord> records = task.flush();
            assertEquals(2, records.size());
            assertEquals("open", records.get(0).event());
            assertEquals("C100", records.get(0).id());
            assertEquals("pass_out", records.get(1).event());
            assertEquals("粤B00001", records.get(1).id());
            assertEquals(0, task.stats().failed());
        }
    }

    /**
     * LazyTask 窗口生命周期：add 累积去重，peek 惰性读取不消费窗口，flush 清空并输出，
     * stats 计数与 pending 一致，close 幂等且关闭后拒绝写入。
     */
    @Test
    void lazyTaskPeekFlushStatsAndCloseExposeWindowLifecycle() {
        try (LazyTask task = TaskPortal.lazy("barrier-gate").taskId("window-1").open()) {
            task.add(raw("plateNo", "粤B1", "eventType", "pass",
                    "passTime", "2026-12-24 10:00:02", "externalId", "2"));
            task.add(raw("plateNo", "粤B1", "eventType", "open",
                    "passTime", "2026-12-24 10:00:01", "externalId", "1"));
            task.add(raw("plateNo", "粤B1", "eventType", "open",
                    "passTime", "2026-12-24 10:00:01", "externalId", "1"));

            assertEquals(2, task.pending());
            List<LazyRecord> view = task.peek();
            assertEquals(List.of("1", "2"), view.stream().map(LazyRecord::idempotencyKey).toList());
            assertEquals(2, task.pending(), "peek 不得清空窗口");

            List<LazyRecord> flushed = task.flush();
            assertEquals(List.of("1", "2"), flushed.stream().map(LazyRecord::idempotencyKey).toList());
            assertEquals(0, task.pending());
            assertTrue(task.peek().isEmpty());

            LazyTaskStats stats = task.stats();
            assertEquals(3, stats.received());
            assertEquals(3, stats.normalized());
            assertEquals(2, stats.accepted());
            assertEquals(1, stats.duplicates());
            assertEquals(2, stats.emitted());
            assertEquals(1, stats.flushes());
            assertEquals(0, stats.failed());
            assertEquals(0, stats.pending());

            task.close();
            task.close();
            assertTrue(task.isClosed());
            assertThrows(IllegalStateException.class, () -> task.add(raw(
                    "plateNo", "粤B1", "eventType", "open",
                    "passTime", "2026-12-24 10:00:05", "externalId", "3")));
        }
        try (LazyTask closedFlush = TaskPortal.lazy("barrier-gate").taskId("window-2").open()) {
            closedFlush.close();
            assertThrows(IllegalStateException.class, closedFlush::flush);
        }
    }

    /**
     * 自动窗口监听：配置 onBatch 后窗口自首条记录起到期自动输出并回调；下一批 add 开启新窗口；
     * 关闭时尚未刷新的记录作为最后一批交给监听器。
     */
    @Test
    void lazyTaskListenerReceivesAutoWindowAndCloseBatches() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        CountDownLatch second = new CountDownLatch(1);
        List<List<LazyRecord>> batches = new CopyOnWriteArrayList<>();
        AtomicInteger batchIndex = new AtomicInteger();
        LazyTask task = TaskPortal.lazy("barrier-gate")
                .taskId("auto-window")
                .window(Duration.ofMillis(80))
                .onBatch((taskId, batch) -> {
                    batches.add(batch);
                    if (batchIndex.incrementAndGet() == 1) {
                        first.countDown();
                    } else {
                        second.countDown();
                    }
                })
                .open();
        try {
            task.add(raw("plateNo", "粤B11111", "eventType", "open",
                    "passTime", "2026-12-24 10:00:02", "externalId", "w1"));
            task.add(raw("plateNo", "粤B11111", "eventType", "pass",
                    "passTime", "2026-12-24 10:00:01", "externalId", "w2"));
            assertTrue(first.await(3, TimeUnit.SECONDS), "首个窗口应到期自动刷新");
            assertEquals(0, task.pending());
            assertEquals(List.of("w2", "w1"), batches.get(0).stream().map(LazyRecord::idempotencyKey).toList());

            task.add(raw("plateNo", "粤B22222", "eventType", "open",
                    "passTime", "2026-12-24 10:00:05", "externalId", "w3"));
            assertTrue(second.await(3, TimeUnit.SECONDS), "下一批 add 应开启新窗口并再次刷新");
            assertEquals(List.of("w3"), batches.get(1).stream().map(LazyRecord::idempotencyKey).toList());
            assertEquals(2, task.stats().flushes());
            assertEquals(3, task.stats().emitted());
        } finally {
            task.close();
        }

        List<List<LazyRecord>> closeBatches = new ArrayList<>();
        LazyTask closing = TaskPortal.lazy("access-control")
                .taskId("close-flush")
                .onBatch((taskId, batch) -> closeBatches.add(batch))
                .autoFlush(false)
                .open();
        closing.add(raw("cardNo", "C9", "eventType", "刷卡开门",
                "occurredAt", "2026-12-24 09:00:00", "externalId", "c9"));
        closing.close();
        assertEquals(1, closeBatches.size(), "关闭时应把待处理记录交给监听器");
        assertEquals("c9", closeBatches.get(0).get(0).idempotencyKey());
    }

    /**
     * 窗口上限：maxRecords 达到上限且有监听器时自动轮转输出旧批次并继续接收新记录，close 输出剩余批次，全部唯一记录不丢失。
     */
    @Test
    void lazyTaskMaxRecordsRotatesBatchesToListenerWithoutLoss() {
        List<List<LazyRecord>> batches = new ArrayList<>();
        try (LazyTask task = TaskPortal.lazy("barrier-gate")
                .taskId("bounded")
                .maxRecords(2)
                .autoFlush(false)
                .onBatch((taskId, batch) -> batches.add(batch))
                .open()) {
            task.add(raw("plateNo", "粤B1", "eventType", "open",
                    "passTime", "2026-12-24 10:00:00", "externalId", "1"));
            task.add(raw("plateNo", "粤B2", "eventType", "open",
                    "passTime", "2026-12-24 10:00:01", "externalId", "2"));
            task.add(raw("plateNo", "粤B3", "eventType", "open",
                    "passTime", "2026-12-24 10:00:02", "externalId", "3"));
            assertEquals(1, batches.size(), "达到上限应轮转输出旧批次");
            assertEquals(List.of("1", "2"),
                    batches.get(0).stream().map(LazyRecord::idempotencyKey).toList());
            assertEquals(1, task.pending());
        }
        assertEquals(2, batches.size(), "close 应输出剩余批次");
        assertEquals(List.of("3"), batches.get(1).stream().map(LazyRecord::idempotencyKey).toList());
    }

    /**
     * 构造 Map 原始数据（保持插入顺序）。
     *
     * @param pairs 交替的键值对
     * @return Map
     */
    private static Map<String, Object> raw(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    /**
     * 模拟已反序列化的车闸推送 Bean（验证 bean 数据转换器与车闸插件协同）。
     */
    public static class BarrierPush {
        /**
         * 车牌号
         */
        private final String plateNo;

        /**
         * 车闸标识
         */
        private final String gateId;

        /**
         * 事件类型
         */
        private final String eventType;

        /**
         * 过车时间
         */
        private final String passTime;

        /**
         * 外部事件 ID
         */
        private final String externalId;

        /**
         * 构造。
         *
         * @param plateNo    车牌号
         * @param gateId     车闸标识
         * @param eventType  事件类型
         * @param passTime   过车时间
         * @param externalId 外部事件 ID
         */
        public BarrierPush(String plateNo, String gateId, String eventType, String passTime, String externalId) {
            this.plateNo = plateNo;
            this.gateId = gateId;
            this.eventType = eventType;
            this.passTime = passTime;
            this.externalId = externalId;
        }

        /**
         * 车牌号。
         *
         * @return 车牌号
         */
        public String getPlateNo() {
            return plateNo;
        }

        /**
         * 车闸标识。
         *
         * @return 标识
         */
        public String getGateId() {
            return gateId;
        }

        /**
         * 事件类型。
         *
         * @return 事件类型
         */
        public String getEventType() {
            return eventType;
        }

        /**
         * 过车时间。
         *
         * @return 时间文本
         */
        public String getPassTime() {
            return passTime;
        }

        /**
         * 外部事件 ID。
         *
         * @return 事件 ID
         */
        public String getExternalId() {
            return externalId;
        }
    }
}
