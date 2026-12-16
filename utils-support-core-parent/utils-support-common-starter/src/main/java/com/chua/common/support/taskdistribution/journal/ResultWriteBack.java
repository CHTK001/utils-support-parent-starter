package com.chua.common.support.taskdistribution.journal;

import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 结果写回器：按周期扫描本地流水，把执行结果重试写回派发节点。
 *
 * <p>语义：</p>
 * <ul>
 *     <li>派发节点在线 → 立即送达并删除本地流水；</li>
 *     <li>派发节点掉线 → 保留流水（{@code store-type=file} 时跨重启保留），按指数退避重试；</li>
 *     <li>写回成功 → 删除流水（派发节点收口后也会删自己的记录）。</li>
 * </ul>
 *
 * <p>线程与调度都是内部实现细节，调用方只关心 {@link #enqueue} 与 {@link #pending()}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class ResultWriteBack implements AutoCloseable {

    /**
     * 流水
     */
    private final ResultJournal journal;

    /**
     * 发送器
     */
    private final ResultSender sender;

    /**
     * 扫描周期（毫秒）
     */
    private final long intervalMs;

    /**
     * 基础退避（毫秒）
     */
    private final long baseBackoffMs;

    /**
     * 最大退避（毫秒）
     */
    private final long maxBackoffMs;

    /**
     * 发送计数（成功 / 失败），仅用于诊断
     */
    private final AtomicLong sent = new AtomicLong();

    /**
     * 失败计数
     */
    private final AtomicLong failed = new AtomicLong();

    /**
     * 调度器，{@link #start()} 时创建
     */
    private ScheduledExecutorService scheduler;

    /**
     * 构造。
     *
     * @param journal       流水
     * @param sender        发送器
     * @param intervalMs    扫描周期
     * @param baseBackoffMs 基础退避
     * @param maxBackoffMs  最大退避
     */
    public ResultWriteBack(ResultJournal journal, ResultSender sender,
                           long intervalMs, long baseBackoffMs, long maxBackoffMs) {
        if (journal == null || sender == null) {
            throw new IllegalArgumentException("journal 与 sender 不能为空");
        }
        this.journal = journal;
        this.sender = sender;
        this.intervalMs = intervalMs > 0 ? intervalMs : 2_000L;
        this.baseBackoffMs = baseBackoffMs > 0 ? baseBackoffMs : 5_000L;
        this.maxBackoffMs = maxBackoffMs > 0 ? maxBackoffMs : 300_000L;
    }

    /**
     * 登记一条待写回结果。
     *
     * @param taskId       任务标识
     * @param sourceNodeId 派发节点标识
     * @param sourceUrl    派发节点地址
     * @param resultJson   结果 JSON
     */
    public void enqueue(String taskId, String sourceNodeId, String sourceUrl, String resultJson) {
        ResultEnvelope envelope = ResultEnvelope.create(taskId, sourceNodeId, sourceUrl, resultJson);
        journal.save(envelope);
        log.info("结果已落待写回流水: taskId={}, source={}", taskId, sourceUrl);
    }

    /**
     * 待写回数量。
     *
     * @return 数量
     */
    public int pending() {
        return journal.size();
    }

    /**
     * 已成功写回次数。
     *
     * @return 次数
     */
    public long sentCount() {
        return sent.get();
    }

    /**
     * 写回失败次数。
     *
     * @return 次数
     */
    public long failedCount() {
        return failed.get();
    }

    /**
     * 启动周期扫描（幂等）。
     */
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = ThreadUtils.newSingleThreadScheduledExecutor(
                ThreadUtils.newThreadFactory("task-result-writeback"));
        scheduler.scheduleWithFixedDelay(this::flushDue, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    /**
     * 立即尝试一轮（供探针/手动触发），不依赖调度器。
     */
    public void flushNow() {
        flushDue();
    }

    /**
     * 扫描并发送到期条目。
     */
    private void flushDue() {
        try {
            List<ResultEnvelope> due = journal.list();
            long now = System.currentTimeMillis();
            for (ResultEnvelope envelope : due) {
                if (envelope.nextAttemptAt() > now) {
                    continue;
                }
                try {
                    if (sender.send(envelope)) {
                        journal.remove(envelope.taskId());
                        sent.incrementAndGet();
                        log.info("结果已写回派发节点: taskId={}", envelope.taskId());
                    } else {
                        journal.save(envelope.failed(baseBackoffMs, maxBackoffMs));
                        failed.incrementAndGet();
                    }
                } catch (Exception error) {
                    journal.save(envelope.failed(baseBackoffMs, maxBackoffMs));
                    failed.incrementAndGet();
                    log.warn("结果写回失败，稍后重试: taskId={}, error={}", envelope.taskId(), error.getMessage());
                }
            }
        } catch (RuntimeException error) {
            log.warn("结果写回扫描异常: {}", error.getMessage());
        }
    }

    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        journal.close();
    }
}
