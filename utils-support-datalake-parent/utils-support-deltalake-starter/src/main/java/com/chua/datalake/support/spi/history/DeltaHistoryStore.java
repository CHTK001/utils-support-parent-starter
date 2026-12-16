package com.chua.datalake.support.spi.history;

import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.datalake.support.model.DeltaConfigVersion;
import com.chua.datalake.support.model.DeltaEvent;
import com.chua.datalake.support.model.DeltaPage;
import com.chua.datalake.support.model.DeltaShardStat;
import com.chua.datalake.support.model.DeltaTimeRange;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 数据历史版本与时间旅行 SPI 门户（模块名 {@code deltaLake}）。
 *
 * <p> append-only 事件日志的读写面：
 * <ul>
 *   <li>写入：{@link #append(DeltaEvent)} —— 分配全局单调 seq 并按分片键路由落盘；</li>
 *   <li>时间旅行：{@link #asOfSeq(long)} / {@link #asOfTime(LocalDateTime)} —— 按位点或时刻读事件流；</li>
 *   <li>区间读：{@link #readRange(DeltaTimeRange)} —— 按时间窗或 seq 窗批量读（回放/补数）；</li>
 *   <li>配置版本：{@link #saveConfigVersion} / {@link #configVersions} / {@link #latestConfigVersion}。</li>
 * </ul>
 * 取用统一走 {@code ServiceProvider.of(DeltaHistoryStore.class).getExtension("jdbc")}，
 * 不直接 {@code new} 实现类。内置实现 {@code JdbcDeltaHistoryStore}（SPI 名 {@code jdbc}），
 * 无数据源时宿主不装配本门户，调用方按 null 降级（功能未开放），不伪造数据。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface DeltaHistoryStore {

    /** SPI 扩展名。 */
    String SPI_NAME = "delta-history-store";

    /** 本模块默认实现名。 */
    String DEFAULT_NAME = "jdbc";

    /**
     * 追加一条事件（分配全局 seq 并落盘分片表）。
     *
     * @param event 事件（{@code seq} 与 {@code ingestTime} 由实现回填）
     * @return 已分配的 seq
     */
    long append(DeltaEvent event);

    /**
     * 批量追加（同批共用同一 seq 区段；实现可整批回滚，调用方不感知中间态）。
     *
     * @param events 事件列表
     * @return 实际写入行数
     */
    int appendAll(List<DeltaEvent> events);

    /**
     * 时间旅行（按位点）：读 {@code seq <= asOfSeq} 的全部事件（按 seq 升序）。
     *
     * @param asOfSeq 位点（闭）
     * @return 事件列表（不可变副本）
     */
    List<DeltaEvent> asOfSeq(long asOfSeq);

    /**
     * 时间旅行（按时刻）：读 {@code ingestTime <= asOf}（闭）的全部事件（按 seq 升序）。
     *
     * @param asOf 时刻
     * @return 事件列表
     */
    List<DeltaEvent> asOfTime(LocalDateTime asOf);

    /**
     * 区间读：时间窗与 seq 窗取交集后按 seq 升序返回（补数/回放用）。
     *
     * @param range 区间（时间窗与 seq 窗任一为空表示不限）
     * @return 事件列表
     */
    List<DeltaEvent> readRange(DeltaTimeRange range);

    /**
     * 区间计数（不拉明细，供 UI 展示总量）。
     *
     * @param range 区间
     * @return 行数
     */
    long countRange(DeltaTimeRange range);

    /**
     * 当前已分配的最大 seq；无数据返回 0。
     */
    long maxSeq();

    /**
     * 保存一条配置版本（管线 DSL 等；追加一行不覆盖）。
     *
     * @param bizKey  业务键（如 pipelineId）
     * @param content 配置原文（DSL JSON）
     * @param operator 操作人（可为空）
     * @return 新版本号（从 1 起递增）
     */
    long saveConfigVersion(String bizKey, String content, String operator);

    /**
     * 某业务键的全部配置版本（按版本升序）。
     *
     * @param bizKey 业务键
     * @return 版本列表
     */
    List<DeltaConfigVersion> configVersions(String bizKey);

    /**
     * 某业务键的最新配置版本，无记录返回 null（回滚即按此版本再存一版）。
     *
     * @param bizKey 业务键
     * @return 最新版本，无记录返回 null
     */
    DeltaConfigVersion latestConfigVersion(String bizKey);

    /**
     * 当前分片粒度（默认按天）。
     */
    ShardKey shardKey();

    /**
     * 已确保存在的物理分片表名集合（诊断用）。
     */
    Set<String> shardTables();

    /**
     * 区间分页读（区间先按全量口径收窄，再按页截断；供管理台分页浏览）。
     *
     * @param range    区间（时间窗与 seq 窗任一为空表示不限）
     * @param pageNum  页码（从 1 起；非正按 1 处理）
     * @param pageSize 每页条数（非正表示不截断，整段返回一页）
     * @return 分页结果（总数与 {@link #countRange} 同口径）
     */
    DeltaPage readRangePage(DeltaTimeRange range, int pageNum, int pageSize);

    /**
     * 各物理分片表盘点（行数与受理时刻跨度，只读）。
     *
     * @return 按物理表名升序的分片统计列表
     */
    List<DeltaShardStat> shardStats();
}
