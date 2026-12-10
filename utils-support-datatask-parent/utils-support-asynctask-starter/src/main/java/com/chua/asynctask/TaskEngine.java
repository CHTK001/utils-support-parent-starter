package com.chua.asynctask;

import com.chua.asynctask.event.TaskEvent;
import com.chua.asynctask.pipeline.TaskPipeline;
import com.chua.asynctask.runtime.Task;
import com.chua.asynctask.runtime.TaskSpec;
import com.chua.asynctask.runtime.TaskState;
import com.chua.asynctask.spi.TaskHandler;
import com.chua.asynctask.spi.TaskListener;
import com.chua.asynctask.spi.TaskResult;
import com.chua.asynctask.store.TaskSnapshot;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 异步任务引擎（门户）。
 *
 * <p>职责边界：只负责「一次任务怎么跑、跑到哪、能不能停」；<b>不负责</b>何时触发
 * （cron/选主属调度器，如 {@code spring-support-job-starter}）。</p>
 *
 * <p>{@link #submit(TaskSpec)} 返回即受理，<b>不代表执行完成</b>；要等结果用
 * {@link #run(TaskSpec)}（同步，供调度器适配）或订阅 {@link #events()}。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskEngine extends AutoCloseable {

    /**
     * 异步提交（受理即返回）。
     *
     * @param spec 规格
     * @return 受理回执
     * @throws com.chua.asynctask.exception.TaskRejectedException 队列已满、互斥拒绝或链深超限
     */
    TaskRef submit(TaskSpec spec);

    /**
     * 同步执行（阻塞当前线程直到终态）。
     *
     * <p>供调度器适配：调用方应已在线程池/虚拟线程上，避免阻塞 Web 线程。</p>
     *
     * @param spec 规格
     * @return 成功结果
     * @throws com.chua.asynctask.exception.TaskException 失败、超时、取消或跳过
     */
    TaskResult run(TaskSpec spec);

    /**
     * 请求取消。
     *
     * @param taskId 任务标识
     * @return 状态被推进返回 true；任务不存在或已是终态返回 false
     */
    boolean cancel(String taskId);

    /**
     * 查询任务快照。
     *
     * @param taskId 任务标识
     * @return 任务
     */
    Optional<Task> find(String taskId);

    /**
     * 按链路列出任务（新→旧）。
     *
     * @param taskTraceId 链路标识
     * @return 任务列表
     */
    List<Task> list(String taskTraceId);

    /**
     * 最近的完成记录（新→旧）。
     *
     * @param limit 条数上限
     * @return 任务列表
     */
    List<Task> recent(int limit);

    /**
     * 事件流（多订阅者，慢订阅者会丢帧而不是阻塞执行）。
     *
     * @return 事件流
     */
    Flux<TaskEvent> events();

    /**
     * 补发某任务在给定序号之后的事件（SSE 断线续传）。
     *
     * @param taskId 任务标识
     * @param after  上次收到的序号，-1 表示全量
     * @return 事件列表（旧→新），超出环形容量时只返回保留窗口内的
     */
    java.util.List<TaskEvent> eventsSince(String taskId, long after);

    /**
     * 注册处理器。
     *
     * @param handler 处理器
     * @throws IllegalStateException 同名已注册
     */
    void register(TaskHandler handler);

    /**
     * 注销处理器。
     *
     * @param name 名称
     * @return 存在并移除返回 true
     */
    boolean unregister(String name);

    /**
     * 已注册处理器名。
     *
     * @return 名称集合
     */
    Set<String> handlerNames();

    /**
     * 注册过滤器链。
     *
     * @param pipeline 链
     */
    void registerPipeline(TaskPipeline pipeline);

    /**
     * 注册生命周期监听器。
     *
     * @param listener 监听器
     */
    void addListener(TaskListener listener);

    /**
     * 运行统计。
     *
     * @return 统计快照
     */
    TaskEngineStats stats();

    /**
     * 指标快照。
     *
     * @return 按处理器聚合的指标
     */
    TaskMetrics metrics();

    /**
     * 从台账读快照（内存里没有的，比如重启前的历史）。
     *
     * @param taskId 任务标识
     * @return 快照；未接台账或不存在时为空
     */
    Optional<TaskSnapshot> stored(String taskId);

    /**
     * 从台账读最近记录。
     *
     * @param state 状态过滤，空表示全部
     * @param limit 条数上限
     * @return 快照列表（新→旧）
     */
    List<TaskSnapshot> storedRecent(TaskState state, int limit);

    /**
     * 重置一个已知任务为可再次入队（重启恢复用）。
     *
     * <p>把台账里的 {@code QUEUED}/{@code RUNNING} 记录按原 taskId、链路与参数重新提交；
     * 处理器必须已注册，否则该记录被跳过而不是让恢复整体失败。</p>
     *
     * @param snapshot 历史快照
     * @return 重新入队返回 true；处理器缺失或已终态返回 false
     */
    boolean resume(TaskSnapshot snapshot);

    /**
     * 关闭引擎（停止接单并中断在跑任务）。
     */
    @Override
    void close();
}
