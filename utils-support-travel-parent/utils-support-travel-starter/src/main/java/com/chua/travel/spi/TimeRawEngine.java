package com.chua.travel.spi;

import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.model.TimeRawPage;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.model.TimeRawStat;

import java.util.List;
import java.util.Set;

/**
 * 时间回溯存储门户：原始记录的追加、按时间/位点回溯、行版本链与策略清理。
 *
 * <p>SPI 索引：{@code META-INF/extensions/com.chua.travel.spi.TimeRawEngine}，
 * 取用统一走 {@code ServiceProvider.of(TimeRawEngine.class).getExtension(name)}；
 * 有数据源/连接参数的实现由宿主经 {@code getNewExtension(name, args...)} 创建或
 * 构造后 {@code withXxx} 接线。</p>
 *
 * <h2>能力语义</h2>
 * <ul>
 *   <li>{@link #supportsSharding()} 只回答「本实现是否按分片组织数据」，
 *       不代表后端一定物理分表；JDBC 实现委托 {@code Engine} 的 {@code ShardRule}，
 *       Redis 等实现用自建分片键，宿主无需区分；</li>
 *   <li>{@link #append} 失败必须抛异常，不得静默丢记录；</li>
 *   <li>{@link #read} 只返回未过期记录（过期数据由 {@link #purge} 或查询期清理删除），
 *       总数口径与 {@link #count} 一致。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.53
 */
public interface TimeRawEngine {

    /**
     * 引擎标识（SPI 名，如 {@code jdbc} / {@code memory} / {@code redis}）。
     *
     * @return 引擎名
     */
    String engine();

    /**
     * 当前是否可接受调用（资源已装配且未关闭；不探测后端实时可达性）。
     *
     * @return 可用返回 true
     */
    boolean available();

    /**
     * 追加一条记录（分配全局 seq 并落盘）。
     *
     * @param record 记录
     * @return 已分配的 seq
     */
    long append(TimeRawRecord record);

    /**
     * 批量追加（同批共用序号区段，实现可整批回滚）。
     *
     * @param records 记录列表
     * @return 实际写入条数
     */
    int appendAll(List<TimeRawRecord> records);

    /**
     * 按序号取一条记录。
     *
     * @param seq 序号
     * @return 记录，不存在返回 null
     */
    TimeRawRecord get(long seq);

    /**
     * 分页回溯查询。
     *
     * @param query 条件
     * @return 分页结果
     */
    TimeRawPage read(TimeRawQuery query);

    /**
     * 计数（与 {@link #read} 同口径）。
     *
     * @param query 条件
     * @return 命中条数
     */
    long count(TimeRawQuery query);

    /**
     * 当前已分配的最大序号；无数据返回 0。
     *
     * @return 最大序号
     */
    long maxSeq();

    /**
     * 按策略预览可清理条数（只读）。
     *
     * @param policy 策略
     * @return 可清理条数
     */
    long cleanable(CleanPolicy policy);

    /**
     * 按策略执行清理（过期时刻优先，其次保留天数/最大条数）。
     *
     * @param policy 策略
     * @param limit  单次上限（非正表示不限）
     * @return 实际清理条数
     */
    int purge(CleanPolicy policy, int limit);

    /**
     * 物理分片盘点。
     *
     * @return 按分片名升序
     */
    List<TimeRawStat> shardStats();

    /**
     * 是否按分片组织数据。
     *
     * @return 支持返回 true
     */
    boolean supportsSharding();

    /**
     * 分片粒度。
     *
     * @return 分片键；不支持分片时返回 null
     */
    ShardKey shardKey();

    /**
     * 已确保存在的物理分片名集合（诊断用，可能不含历史遗留分片）。
     *
     * @return 分片名集合
     */
    Set<String> shardTables();

    /**
     * 关闭并释放资源（幂等）。
     */
    default void close() {
    }
}
