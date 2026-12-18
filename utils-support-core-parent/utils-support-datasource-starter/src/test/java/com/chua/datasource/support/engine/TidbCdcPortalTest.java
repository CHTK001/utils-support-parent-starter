package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.directory.CdcEventJson;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TiDB CDC 门户测试：SPI 可达性、协议判定与「探测失败可读」三件事。
 *
 * <p>门户口径：调用方只经 {@code ServiceProvider.of(CdcEngine.class)} 与
 * {@code probe/subscribe} 使用，不直接 new 实现；本测试锁住这两条入口的行为。</p>
 *
 * <p>不连云库：TiDB 实例不在验收环境里，真实链路（轮询快照差异抓到 INSERT/UPDATE/DELETE）
 * 需要 TiDB 服务端，属未实测项，见模块 docs/MODULE.md §6。</p>
 */
class TidbCdcPortalTest {

    /**
     * SPI 能按别名 {@code tidb} 取到实现，且只接管 tidb 协议。
     */
    @Test
    void cdcEngineResolvesByTidbAlias() {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("tidb");
        assertNotNull(engine, "tidb 别名必须在 CdcEngine 索引里登记");
        assertEquals("tidb-snapshot-diff", engine.kind());
        assertTrue(engine.supports("tidb"));
        assertTrue(engine.supports("TIDB"));
        assertFalse(engine.supports("mysql"), "mysql 归 binlog 实现，TiDB 轮询式不得抢答");
        assertNull(engine.position(), "未订阅时位点必须为空，不能伪造读数");
    }

    /**
     * 连接串不可解析时 probe 返回不可用 + 原因，不抛裸异常。
     */
    @Test
    void probeReportsUnparsableUrl() {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("tidb");
        CdcCapability capability = engine.probe("not-a-jdbc-url", "root", "x", Map.of());
        assertFalse(capability.available());
        assertTrue(capability.reasons().stream().anyMatch(r -> r != null && !r.isBlank()),
                "必须给出不可用原因，不能只返回 false");
        assertFalse(capability.hints().isEmpty(), "必须给出修复建议");
    }

    /**
     * 空回调属于调用方违约，subscribe 必须显式拒绝。
     */
    @Test
    void subscribeRejectsNullHandler() {
        CdcEngine engine = ServiceProvider.of(CdcEngine.class).getExtension("tidb");
        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> engine.subscribe("jdbc:tidb://127.0.0.1:4000/test", "root", "", null, null, null));
        assertNotNull(error.getMessage());
        engine.stop();
    }

    /**
     * 事件 JSON 与 datapool 的 Debezium 解析口径一致（op/before/after/source.db/source.table）。
     */
    @Test
    void eventJsonMatchesDebeziumShape() {
        CdcEvent event = new CdcEvent("UPDATE", "app", "orders",
                Map.of("id", 1), Map.of("id", 1, "name", "a\"b", "qty", 3), 1700000000000L, null);
        String json = CdcEventJson.toDebeziumJson(event);
        assertTrue(json.contains("\"op\":\"u\""), json);
        assertTrue(json.contains("\"source\":{\"db\":\"app\",\"table\":\"orders\"}"), json);
        assertTrue(json.contains("\"name\":\"a\\\"b\""), "字符串必须转义: " + json);
        assertTrue(json.contains("\"qty\":3"), "数字必须原样输出: " + json);
        assertTrue(json.contains("\"ts_ms\":1700000000000"), json);
        assertEquals("{\"op\":\"d\",\"before\":{},\"after\":{},\"source\":{\"db\":null,\"table\":null},\"ts_ms\":0}",
                CdcEventJson.toDebeziumJson(new CdcEvent("DELETE", null, null, Map.of(), Map.of(), 0L, null)),
                "空行必须输出空对象而不是省略字段");
    }

    /**
     * 声明式动作清单只暴露 cancel-ddl，且未注入数据源时执行给出可读原因。
     */
    @Test
    void clusterManagerDeclaresOnlyCancelDdl() {
        var manager = ServiceProvider.of(com.chua.datasource.support.cluster.ClusterManager.class)
                .getExtension("tidb");
        assertNotNull(manager, "tidb 别名必须在 ClusterManager 索引里登记");
        assertEquals(List.of("cancel-ddl"), List.copyOf(manager.actions().keySet()));
        var rejected = manager.execute(new com.chua.datasource.support.cluster.ClusterManager.Command(
                "drop-cluster", Map.of()));
        assertFalse(rejected.success());
        assertTrue(rejected.message().contains("不支持"), rejected.message());
        var invalid = manager.execute(new com.chua.datasource.support.cluster.ClusterManager.Command(
                "cancel-ddl", Map.of("jobId", "abc")));
        assertFalse(invalid.success(), "非数字任务 ID 必须拒绝，不能拼进 SQL");
        var noDataSource = manager.execute(new com.chua.datasource.support.cluster.ClusterManager.Command(
                "cancel-ddl", Map.of("jobId", "7")));
        assertFalse(noDataSource.success());
        assertTrue(noDataSource.message().contains("未注入数据源"), noDataSource.message());
    }
}
