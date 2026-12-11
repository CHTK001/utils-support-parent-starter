package com.chua.asynctask;

import com.chua.asynctask.event.TaskEvent;
import com.chua.asynctask.event.TaskEventType;
import com.chua.asynctask.exception.IllegalTaskStateException;
import com.chua.asynctask.exception.TaskCancelledException;
import com.chua.asynctask.exception.TaskException;
import com.chua.asynctask.exception.TaskRejectedException;
import com.chua.asynctask.exception.TaskTimeoutException;
import com.chua.asynctask.pipeline.TaskPipeline;
import com.chua.asynctask.runtime.OnConflict;
import com.chua.asynctask.runtime.Task;
import com.chua.asynctask.runtime.TaskCancellation;
import com.chua.asynctask.runtime.TaskContext;
import com.chua.asynctask.runtime.TaskGuard;
import com.chua.asynctask.runtime.TaskSpec;
import com.chua.asynctask.runtime.TaskState;
import com.chua.asynctask.runtime.TaskStateMachine;
import com.chua.asynctask.spi.TaskHandler;
import com.chua.asynctask.spi.TaskListener;
import com.chua.asynctask.spi.TaskResult;
import com.chua.asynctask.store.TaskSnapshot;
import com.chua.asynctask.store.TaskStore;
import com.chua.common.support.task.timer.Timer;
import com.chua.common.support.task.timer.TimerTask;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 默认任务引擎：reactor 受理 + 虚拟线程执行。
 *
 * <p>数据流：{@code submit} 落 {@link Sinks.Many} 受理队列 → {@code flatMap} 按
 * {@code maxRunning} 并发派发 → 每次派发在虚拟线程上顺序执行「准入 → 冷却 → 重播循环 →
 * 终态 → 派生下一个任务」。reactor 只负责受理与异步边界，业务链是顺序 Java，
 * 因此取消、超时、重播的语义都集中在一处，不用在 operator 之间推演。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
@Slf4j
public final class DefaultTaskEngine implements TaskEngine {

    /**
     * 恢复任务时预留的链深余量
     */
    private static final int DEFAULT_RESUME_DEPTH = 32;

    /**
     * 引擎配置
     */
    private final TaskEngineSetting setting;

    /**
     * 虚拟线程执行器
     */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    /**
     * 虚拟线程调度器（reactor 异步边界）
     */
    private final Scheduler scheduler = Schedulers.fromExecutor(executor);

    /**
     * 受理队列（容量受限，溢出即拒收）
     */
    private final Sinks.Many<Task> intake;

    /**
     * 事件出口
     */
    private final Sinks.Many<TaskEvent> events = Sinks.many().multicast()
            .onBackpressureBuffer(512, false);

    /**
     * 处理器表
     */
    private final Map<String, TaskHandler> handlers = new ConcurrentHashMap<>();

    /**
     * 过滤器链表
     */
    private final Map<String, TaskPipeline> pipelines = new ConcurrentHashMap<>();

    /**
     * 任务表（含完成记录，按容量淘汰）
     */
    private final Map<String, Task> tasks = new ConcurrentHashMap<>();

    /**
     * 完成顺序（用于淘汰）
     */
    private final Map<String, Long> completedAt = Collections.synchronizedMap(new LinkedHashMap<>());

    /**
     * 取消令牌表
     */
    private final Map<String, TaskCancellation> cancellations = new ConcurrentHashMap<>();

    /**
     * 延迟任务句柄（用于取消延迟中的任务）
     */
    private final Map<String, TimerTask> delayed = new ConcurrentHashMap<>();

    /**
     * 时间轮：延迟入队
     */
    private final Timer timer = Timer.newTimer(512, 10, TimeUnit.MILLISECONDS);

    /**
     * 台账（可空）
     */
    private volatile TaskStore store;

    /**
     * 指标
     */
    private final TaskMetrics metrics = new TaskMetrics();

    /**
     * 事件环形缓冲（SSE 断线续传）
     */
    private final com.chua.asynctask.event.TaskEventBuffer eventBuffer =
            new com.chua.asynctask.event.TaskEventBuffer();

    /**
     * 脚本处理器缓存（引擎名+正文 → 处理器）
     */
    private final Map<String, TaskHandler> scripts = new ConcurrentHashMap<>();

    /**
     * 幂等键 -> 占用中的任务（非终态）
     */
    private final Map<String, java.util.Set<Task>> idemKeys = new ConcurrentHashMap<>();

    /**
     * 幂等键检查锁（防同键并发提交）
     */
    private final Map<String, Object> idemLocks = new ConcurrentHashMap<>();

    /**
     * 监听器
     */
    private final CopyOnWriteArrayList<TaskListener> listeners = new CopyOnWriteArrayList<>();

    /**
     * 准入
     */
    private final TaskGuard guard;

    /**
     * 受理计数
     */
    private final AtomicLong accepted = new AtomicLong();

    /**
     * 成功计数
     */
    private final AtomicLong succeeded = new AtomicLong();

    /**
     * 失败计数
     */
    private final AtomicLong failed = new AtomicLong();

    /**
     * 超时计数
     */
    private final AtomicLong timedOut = new AtomicLong();

    /**
     * 取消计数
     */
    private final AtomicLong cancelled = new AtomicLong();

    /**
     * 跳过计数
     */
    private final AtomicLong skipped = new AtomicLong();

    /**
     * 拒收计数
     */
    private final AtomicLong rejected = new AtomicLong();

    /**
     * 在跑计数
     */
    private final AtomicInteger running = new AtomicInteger();

    /**
     * 任务标识序号
     */
    private final AtomicLong seq = new AtomicLong();

    /**
     * 关闭标记
     */
    private volatile boolean closed;

    /**
     * 构造。
     *
     * @param setting 配置
     */
    public DefaultTaskEngine(TaskEngineSetting setting) {
        this.setting = setting == null ? new TaskEngineSetting() : setting;
        this.guard = new TaskGuard(this.setting.maxRunning());
        this.intake = Sinks.many().unicast()
                .onBackpressureBuffer(new ArrayBlockingQueue<>(this.setting.queueCapacity()));
        this.intake.asFlux()
                .flatMap(task -> Mono.fromRunnable(() -> execute(task)).subscribeOn(scheduler),
                        this.setting.maxRunning())
                .subscribe(null, error -> log.error("[asynctask] 受理链异常", error));
    }

    /**
     * 绑定台账。
     *
     * @param value 台账，null 表示不持久化
     */
    public void setStore(TaskStore value) {
        this.store = value;
    }

    /**
     * 异步提交。
     *
     * @param spec 规格
     * @return 受理回执
     */
    @Override
    public TaskRef submit(TaskSpec spec) {
        ensureOpen();
        Task task = newTask(spec);
        if (task.depth() > spec.maxDepth()) {
            rejected.incrementAndGet();
            throw new TaskRejectedException("任务链深度超过上限 " + spec.maxDepth() + ", taskId=" + task.taskId());
        }
        tasks.put(task.taskId(), task);
        TaskCancellation token = new TaskCancellation();
        cancellations.put(task.taskId(), token);
        task.context(new TaskContext(task, this::publish, token, this::submit));
        try {
            TaskStateMachine.transit(task, TaskState.QUEUED);
        } catch (IllegalTaskStateException error) {
            tasks.remove(task.taskId());
            cancellations.remove(task.taskId());
            throw error;
        }
        persist(task);
        accepted.incrementAndGet();
        long waitMillis = spec.waitMillis(System.currentTimeMillis());
        if (waitMillis > 0L) {
            TimerTask handle = timer.schedule(() -> enqueue(task), waitMillis, TimeUnit.MILLISECONDS);
            if (handle == null) {
                tasks.remove(task.taskId());
                cancellations.remove(task.taskId());
                rejected.incrementAndGet();
                throw new TaskRejectedException("延迟调度被拒绝, taskId=" + task.taskId());
            }
            delayed.put(task.taskId(), handle);
            return new TaskRef(task.taskId(), task.taskTraceId(), task.state());
        }
        Sinks.EmitResult emitted = intake.tryEmitNext(task);
        if (emitted.isFailure()) {
            tasks.remove(task.taskId());
            cancellations.remove(task.taskId());
            rejected.incrementAndGet();
            throw new TaskRejectedException("任务队列已满(" + emitted + "), taskId=" + task.taskId());
        }
        return new TaskRef(task.taskId(), task.taskTraceId(), task.state());
    }

    /**
     * 把任务投递到受理队列（延迟到期后由时间轮调用）。
     *
     * @param task 任务
     */
    private void enqueue(Task task) {
        delayed.remove(task.taskId());
        if (task.state().terminal()) {
            return;
        }
        Sinks.EmitResult emitted = intake.tryEmitNext(task);
        if (emitted.isFailure()) {
            rejected.incrementAndGet();
            finish(task, TaskState.FAILED, "任务队列已满(" + emitted + ")");
        }
    }

    /**
     * 同步执行。
     *
     * @param spec 规格
     * @return 结果
     */
    @Override
    public TaskResult run(TaskSpec spec) {
        TaskRef ref = submit(spec);
        Task task = tasks.get(ref.taskId());
        if (task == null) {
            throw new TaskException("任务受理后丢失: " + ref.taskId());
        }
        try {
            task.awaitFinished();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new TaskCancelledException("等待任务结果时被中断");
        }
        TaskState state = task.state();
        return switch (state) {
            case SUCCEEDED -> task.result() == null ? TaskResult.ok() : task.result();
            case TIMEOUT -> throw new TaskTimeoutException(reasonOf(task, "执行超时"));
            case CANCELLED -> throw new TaskCancelledException(reasonOf(task, "任务已取消"));
            case SKIPPED -> throw new TaskRejectedException(reasonOf(task, "任务被跳过"));
            default -> throw new TaskException(reasonOf(task, "任务失败"));
        };
    }

    /**
     * 请求取消。
     *
     * @param taskId 任务标识
     * @return 状态被推进返回 true
     */
    @Override
    public boolean cancel(String taskId) {
        Task task = tasks.get(taskId);
        if (task == null) {
            return false;
        }
        TaskState state = task.state();
        if (state.terminal()) {
            return false;
        }
        TaskCancellation token = cancellations.get(taskId);
        TimerTask pending = delayed.remove(taskId);
        if (pending != null) {
            timer.cancel(pending);
        }
        if (state == TaskState.QUEUED || state == TaskState.COOLING || state == TaskState.CREATED) {
            boolean moved = finish(task, TaskState.CANCELLED, "取消请求在排队阶段生效");
            if (token != null) {
                token.cancel();
            }
            return moved;
        }
        if (TaskStateMachine.transit(task, TaskState.CANCELLING)) {
            if (token != null) {
                token.cancel();
            }
            return true;
        }
        return false;
    }

    /**
     * 查询任务。
     *
     * @param taskId 任务标识
     * @return 任务
     */
    @Override
    public Optional<Task> find(String taskId) {
        if (taskId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(tasks.get(taskId));
    }

    /**
     * 按链路查询。
     *
     * @param taskTraceId 链路标识
     * @return 任务列表
     */
    @Override
    public List<Task> list(String taskTraceId) {
        if (taskTraceId == null) {
            return List.of();
        }
        List<Task> matched = new ArrayList<>();
        for (Task task : tasks.values()) {
            if (taskTraceId.equals(task.taskTraceId())) {
                matched.add(task);
            }
        }
        matched.sort(Comparator.comparingLong(Task::createdAt).reversed());
        return matched;
    }

    /**
     * 最近记录。
     *
     * @param limit 条数
     * @return 任务列表
     */
    @Override
    public List<Task> recent(int limit) {
        List<Task> all = new ArrayList<>(tasks.values());
        all.sort(Comparator.comparingLong(Task::createdAt).reversed());
        int size = Math.min(Math.max(limit, 0), all.size());
        return all.subList(0, size);
    }

    /**
     * 事件流。
     *
     * @return 事件流
     */
    @Override
    public Flux<TaskEvent> events() {
        return events.asFlux();
    }

    /**
     * 注册处理器。
     *
     * @param handler 处理器
     */
    @Override
    public void register(TaskHandler handler) {
        if (handler == null || handler.name() == null || handler.name().isBlank()) {
            throw new IllegalArgumentException("处理器与名称不能为空");
        }
        TaskHandler exists = handlers.putIfAbsent(handler.name(), handler);
        if (exists != null) {
            throw new IllegalStateException("处理器已注册: " + handler.name());
        }
    }

    /**
     * 注销处理器。
     *
     * @param name 名称
     * @return 存在并移除返回 true
     */
    @Override
    public boolean unregister(String name) {
        return name != null && handlers.remove(name) != null;
    }

    /**
     * 已注册处理器名。
     *
     * @return 名称集合
     */
    @Override
    public Set<String> handlerNames() {
        return Set.copyOf(handlers.keySet());
    }

    /**
     * 注册过滤器链。
     *
     * @param pipeline 链
     */
    @Override
    public void registerPipeline(TaskPipeline pipeline) {
        if (pipeline == null || pipeline.id() == null) {
            throw new IllegalArgumentException("过滤器链与标识不能为空");
        }
        pipelines.put(pipeline.id(), pipeline);
    }

    /**
     * 注册监听器。
     *
     * @param listener 监听器
     */
    @Override
    public void addListener(TaskListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    /**
     * 统计快照。
     *
     * @return 统计
     */
    @Override
    public TaskEngineStats stats() {
        int queued = 0;
        for (Task task : tasks.values()) {
            TaskState state = task.state();
            if (state == TaskState.QUEUED || state == TaskState.COOLING) {
                queued++;
            }
        }
        return new TaskEngineStats(accepted.get(), succeeded.get(), failed.get(), timedOut.get(),
                cancelled.get(), skipped.get(), rejected.get(), running.get(), queued);
    }

    /**
     * 指标。
     *
     * @return 指标对象（自身线程安全）
     */
    @Override
    public TaskMetrics metrics() {
        return metrics;
    }

    /**
     * 从台账读快照。
     *
     * @param taskId 任务标识
     * @return 快照
     */
    @Override
    public Optional<TaskSnapshot> stored(String taskId) {
        TaskStore current = store;
        if (current == null || taskId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(current.find(taskId));
    }

    /**
     * 从台账读最近记录。
     *
     * @param state 状态过滤
     * @param limit 条数
     * @return 快照列表
     */
    @Override
    public List<TaskSnapshot> storedRecent(TaskState state, int limit) {
        TaskStore current = store;
        if (current == null) {
            return List.of();
        }
        return current.recent(state, limit);
    }

    /**
     * 重启恢复：按台账记录重新入队。
     *
     * @param snapshot 历史快照
     * @return 重新入队返回 true
     */
    @Override
    public boolean resume(TaskSnapshot snapshot) {
        if (snapshot == null || snapshot.handler() == null) {
            return false;
        }
        if (snapshot.state() != null && snapshot.state().terminal()) {
            return false;
        }
        if (!handlers.containsKey(snapshot.handler())) {
            // 脚本任务的正文不在台账里（只存 handler 名），无法恢复，按跳过处理
            log.warn("[asynctask] 恢复跳过: 处理器未注册 task={} handler={}",
                    snapshot.taskId(), snapshot.handler());
            return false;
        }
        try {
            long remaining = snapshot.planAt() > 0 ? snapshot.planAt() - System.currentTimeMillis() : 0L;
            submit(TaskSpec.builder(snapshot.handler())
                    .taskId(snapshot.taskId())
                    .taskTraceId(snapshot.taskTraceId())
                    .parentTaskId(snapshot.parentTaskId())
                    .param(snapshot.param())
                    .replay(Math.max(snapshot.replay(), 1))
                    .maxDepth(Math.max(snapshot.depth() + DEFAULT_RESUME_DEPTH, snapshot.depth()))
                    .delayMillis(Math.max(remaining, 0L))
                    .build());
            return true;
        } catch (RuntimeException error) {
            log.warn("[asynctask] 恢复任务失败 task={} cause={}", snapshot.taskId(), error.getMessage());
            return false;
        }
    }

    /**
     * 关闭引擎。
     */
    @Override
    public void close() {
        closed = true;
        intake.tryEmitComplete();
        for (Task task : tasks.values()) {
            if (!task.state().terminal()) {
                TaskCancellation token = cancellations.get(task.taskId());
                if (token != null) {
                    token.cancel();
                }
            }
        }
        timer.shutdown();
        executor.shutdownNow();
        events.tryEmitComplete();
        tasks.values().forEach(Task::signalFinished);
    }

    /**
     * 执行一个任务（虚拟线程内顺序执行）。
     *
     * @param task 任务
     */
    private void execute(Task task) {
        if (task.state().terminal()) {
            return;
        }
        TaskContext context = task.context();
        TaskCancellation token = cancellations.get(task.taskId());
        running.incrementAndGet();
        try {
            String idemDenied = checkIdempotency(task);
            if (idemDenied != null) {
                if (task.spec().onConflict() == OnConflict.REJECT) {
                    finish(task, TaskState.FAILED, idemDenied);
                } else {
                    finish(task, TaskState.SKIPPED, idemDenied);
                }
                return;
            }
            String denied = guard.acquire(task);
            if (denied != null) {
                releaseIdempotency(task);
                if (task.spec().onConflict() == OnConflict.REJECT) {
                    finish(task, TaskState.FAILED, denied);
                } else {
                    finish(task, TaskState.SKIPPED, denied);
                }
                return;
            }
            try {
                runBody(task, context, token);
            } finally {
                guard.release(task);
                releaseIdempotency(task);
            }
        } catch (Throwable error) {
            log.warn("[asynctask] 执行异常 task={} cause={}", task.taskId(), error.getMessage(), error);
            finish(task, TaskState.FAILED, messageOf(error));
        } finally {
            running.decrementAndGet();
        }
    }

    /**
     * 任务主体：冷却 → 重播循环 → 终态 → 派生。
     *
     * @param task    任务
     * @param context 上下文
     * @param token   取消令牌
     * @throws Exception 执行失败
     */
    private void runBody(Task task, TaskContext context, TaskCancellation token) throws Exception {
        TaskSpec spec = task.spec();
        awaitCooldown(task, token);
        if (task.state().terminal()) {
            return;
        }
        if (token != null && token.isCancelled()) {
            finish(task, TaskState.CANCELLED, "排队阶段收到取消");
            return;
        }
        ensureRunning(task);
        task.markStart();
        fireStart(context);
        boolean allSuccess = true;
        String lastError = null;
        for (int attempt = 1; attempt <= spec.replay(); attempt++) {
            if (token != null && token.isCancelled()) {
                finish(task, TaskState.CANCELLED, "执行前收到取消");
                return;
            }
            task.attempt(attempt);
            fireExecute(context);
            try {
                TaskResult result = invokeOnce(task, context, token);
                task.result(result);
                if (result == null || !result.success()) {
                    allSuccess = false;
                    lastError = result == null ? "处理器未返回结果" : result.message();
                    if (!spec.replayOnFailure()) {
                        finish(task, TaskState.FAILED, lastError);
                        return;
                    }
                }
            } catch (TaskCancelledException error) {
                finish(task, TaskState.CANCELLED, error.getMessage());
                return;
            } catch (TaskTimeoutException error) {
                finish(task, TaskState.TIMEOUT, error.getMessage());
                return;
            } catch (Throwable error) {
                allSuccess = false;
                lastError = messageOf(error);
                if (token != null && token.isCancelled()) {
                    finish(task, TaskState.CANCELLED, "执行线程被取消");
                    return;
                }
                if (!spec.replayOnFailure()) {
                    finish(task, TaskState.FAILED, lastError);
                    return;
                }
            }
            if (attempt < spec.replay()) {
                guard.armCooldown(task);
                awaitCooldown(task, token);
                if (task.state().terminal()) {
                    return;
                }
                ensureRunning(task);
            }
        }
        if (!allSuccess) {
            finish(task, TaskState.FAILED, lastError);
            return;
        }
        if (finish(task, TaskState.SUCCEEDED, null)) {
            dispatchNext(task);
        }
    }

    /**
     * 检查幂等键：同键有非终态任务时按冲突策略跳过/拒绝。
     *
     * <p>与 {@code exclusiveKey}（运行互斥）不同：幂等键跨「排队 + 冷却 + 运行」三态，
     * 已完成的任务不再挡道（历史可重跑）。</p>
     *
     * @param task 任务
     * @return 原因，为空表示可以继续
     */
    private String checkIdempotency(Task task) {
        String key = task.spec().idempotencyKey();
        if (key == null) {
            return null;
        }
        Object lock = idemLocks.computeIfAbsent(key, ignored -> new Object());
        synchronized (lock) {
            java.util.Set<Task> holders = idemKeys.computeIfAbsent(key,
                    ignored -> java.util.Collections.newSetFromMap(new ConcurrentHashMap<>()));
            for (Task existing : holders) {
                if (existing.taskId().equals(task.taskId())) {
                    continue;
                }
                if (!existing.state().terminal()) {
                    return "幂等键占用中: " + key + " (task=" + existing.taskId()
                            + ", state=" + existing.state() + ")";
                }
            }
            holders.add(task);
        }
        return null;
    }

    /**
     * 释放幂等键占用。
     *
     * @param task 任务
     */
    private void releaseIdempotency(Task task) {
        String key = task.spec().idempotencyKey();
        if (key == null) {
            return;
        }
        Object lock = idemLocks.get(key);
        if (lock == null) {
            return;
        }
        synchronized (lock) {
            java.util.Set<Task> holders = idemKeys.get(key);
            if (holders != null) {
                holders.remove(task);
                if (holders.isEmpty()) {
                    idemKeys.remove(key);
                    idemLocks.remove(key);
                }
            }
        }
    }

    /**
     * 确保任务处于执行态（冷返回后可重新进入）。
     *
     * @param task 任务
     */
    private static void ensureRunning(Task task) {
        if (task.state() == TaskState.QUEUED) {
            TaskStateMachine.transit(task, TaskState.RUNNING);
        }
    }

    /**
     * 冷却等待（虚拟线程睡眠，不占平台线程）。
     *
     * @param task  任务
     * @param token 取消令牌
     * @throws InterruptedException 等待被中断
     */
    private void awaitCooldown(Task task, TaskCancellation token) throws InterruptedException {
        long wait = guard.cooldownRemaining(task);
        if (wait <= 0L) {
            return;
        }
        TaskState current = task.state();
        if (current.terminal() || current == TaskState.CANCELLING) {
            return;
        }
        if (!TaskStateMachine.transit(task, TaskState.COOLING)) {
            return;
        }
        try {
            Thread.sleep(wait);
        } finally {
            if (task.state() == TaskState.COOLING) {
                TaskStateMachine.transit(task, TaskState.QUEUED);
            }
        }
        if (token != null && token.isCancelled()) {
            throw new InterruptedException("冷却期间收到取消");
        }
    }

    /**
     * 执行一轮。
     *
     * @param task    任务
     * @param context 上下文
     * @param token   取消令牌
     * @return 结果
     * @throws Exception 执行失败
     */
    private TaskResult invokeOnce(Task task, TaskContext context, TaskCancellation token) throws Exception {
        TaskSpec spec = task.spec();
        TaskHandler handler = resolveHandler(spec);
        if (handler == null) {
            throw new TaskException("处理器未注册: " + spec.handlerName());
        }
        TaskPipeline pipeline = resolvePipeline(spec.pipelineId());
        Duration timeout = spec.timeout() != null ? spec.timeout() : setting.defaultTimeout();
        Callable<TaskResult> body = () -> pipeline.invoke(context, handler);
        if (timeout == null) {
            if (token != null) {
                token.bind(Thread.currentThread());
            }
            try {
                return body.call();
            } finally {
                if (token != null) {
                    token.unbind();
                }
            }
        }
        FutureTask<TaskResult> future = new FutureTask<>(body);
        Thread worker = Thread.ofVirtual().name("asynctask-" + task.taskId()).start(future);
        if (token != null) {
            token.bind(worker);
        }
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException error) {
            future.cancel(true);
            throw new TaskTimeoutException("执行超时 " + timeout.toMillis() + "ms");
        } catch (InterruptedException error) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new TaskCancelledException("执行线程被中断");
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error fatal) {
                throw fatal;
            }
            throw new TaskException(messageOf(cause), cause);
        } finally {
            if (token != null) {
                token.unbind();
            }
        }
    }

    /**
     * 解析处理器：内联 → 脚本 → 注册表。
     *
     * @param spec 规格
     * @return 处理器，未注册返回 null
     */
    private TaskHandler resolveHandler(TaskSpec spec) {
        if (spec.inlineHandler() != null) {
            return spec.inlineHandler();
        }
        if (spec.script() != null) {
            return scripts.computeIfAbsent(scriptKey(spec.script()),
                    ignored -> new com.chua.asynctask.script.ScriptTaskHandler(
                            spec.handlerName(), spec.script().engine(), spec.script().source()));
        }
        return handlers.get(spec.handler());
    }

    /**
     * 脚本缓存键（同引擎同正文复用同一处理器，命中脚本引擎的编译缓存）。
     *
     * @param script 脚本定义
     * @return 键
     */
    private static String scriptKey(com.chua.asynctask.runtime.TaskScript script) {
        return script.engine() + '\u0000' + script.source();
    }

    /**
     * 解析过滤器链。
     *
     * @param pipelineId 链标识
     * @return 链（未注册回落空链）
     */
    private TaskPipeline resolvePipeline(String pipelineId) {
        String id = pipelineId == null ? TaskPipeline.DEFAULT_ID : pipelineId;
        TaskPipeline pipeline = pipelines.get(id);
        if (pipeline == null) {
            pipeline = pipelines.get(TaskPipeline.DEFAULT_ID);
        }
        return pipeline == null ? TaskPipeline.empty() : pipeline;
    }

    /**
     * 派生下一个任务。
     *
     * @param task 当前任务
     */
    private void dispatchNext(Task task) {
        String next = task.spec().nextTaskId();
        if (next == null) {
            return;
        }
        try {
            submit(TaskSpec.builder(next)
                    .taskTraceId(task.taskTraceId())
                    .parentTaskId(task.taskId())
                    .pipelineId(task.spec().pipelineId())
                    .maxDepth(task.spec().maxDepth())
                    .build());
        } catch (RuntimeException error) {
            log.warn("[asynctask] 派生下一个任务失败 task={} next={} cause={}",
                    task.taskId(), next, error.getMessage());
        }
    }

    /**
     * 写入终态并通知。
     *
     * @param task   任务
     * @param state  终态
     * @param reason 原因
     * @return 本次写入生效返回 true
     */
    private boolean finish(Task task, TaskState state, String reason) {
        boolean moved;
        try {
            moved = TaskStateMachine.transit(task, state);
        } catch (IllegalTaskStateException error) {
            log.warn("[asynctask] 终态迁移被拒绝 task={} from={} to={}", task.taskId(), task.state(), state);
            return false;
        }
        if (!moved) {
            return false;
        }
        if (reason != null) {
            task.error(reason);
        }
        switch (state) {
            case SUCCEEDED -> succeeded.incrementAndGet();
            case FAILED -> failed.incrementAndGet();
            case TIMEOUT -> timedOut.incrementAndGet();
            case CANCELLED -> cancelled.incrementAndGet();
            case SKIPPED -> skipped.incrementAndGet();
            default -> {
            }
        }
        TaskContext context = task.context();
        if (context != null) {
            for (TaskListener listener : listeners) {
                try {
                    listener.onComplete(context, state);
                } catch (Throwable error) {
                    log.warn("[asynctask] 完成回调异常 listener={} cause={}", listener, error.getMessage());
                }
            }
        }
        publish(new TaskEvent(task.taskId(), task.taskTraceId(), TaskEventType.COMPLETE, state,
                task.attempt(), state == TaskState.SUCCEEDED ? 100 : -1, null, reason,
                System.currentTimeMillis(), 0L));
        metrics.record(task.spec().handlerName(), task.costMs(), state);
        persist(task);
        completedAt.put(task.taskId(), System.currentTimeMillis());
        evict();
        task.signalFinished();
        return true;
    }

    /**
     * 写台账（写失败只告警，不影响任务终态）。
     *
     * @param task 任务
     */
    private void persist(Task task) {
        TaskStore current = store;
        if (current == null) {
            return;
        }
        try {
            current.update(snapshotOf(task));
        } catch (Throwable error) {
            log.warn("[asynctask] 台账写入失败 task={} cause={}", task.taskId(), error.getMessage());
        }
    }

    /**
     * 构造台账快照。
     *
     * @param task 任务
     * @return 快照
     */
    private TaskSnapshot snapshotOf(Task task) {
        TaskResult result = task.result();
        return new TaskSnapshot(
                task.taskId(),
                task.taskTraceId(),
                task.parentTaskId(),
                task.spec().handlerName(),
                task.spec().param(),
                task.state(),
                task.attempt(),
                task.spec().replay(),
                task.depth(),
                task.planAt(),
                task.createdAt(),
                task.startAt(),
                task.finishAt(),
                task.costMs(),
                task.error(),
                result == null ? null : result.payload(),
                setting.nodeId(),
                null,
                task.spec().tags());
    }

    /**
     * 淘汰超出保留量的完成记录。
     */
    private void evict() {
        int limit = setting.retainCompleted();
        synchronized (completedAt) {
            while (completedAt.size() > limit) {
                var iterator = completedAt.keySet().iterator();
                if (!iterator.hasNext()) {
                    return;
                }
                String oldest = iterator.next();
                iterator.remove();
                tasks.remove(oldest);
                cancellations.remove(oldest);
            }
        }
    }

    /**
     * 发布事件（先给监听器，再进流；失败只记日志）。
     *
     * @param event 事件
     */
    private void publish(TaskEvent event) {
        TaskEvent stamped = eventBuffer.append(event);
        for (TaskListener listener : listeners) {
            try {
                listener.onEvent(stamped);
            } catch (Throwable error) {
                log.debug("[asynctask] 事件回调异常 listener={} cause={}", listener, error.getMessage());
            }
        }
        events.tryEmitNext(stamped);
    }

    /**
     * 补发某任务在给定序号之后的事件（SSE 断线续传）。
     *
     * @param taskId 任务标识
     * @param after  上次收到的序号，-1 表示全量
     * @return 事件列表（旧→新）
     */
    @Override
    public java.util.List<TaskEvent> eventsSince(String taskId, long after) {
        return eventBuffer.since(taskId, after);
    }

    /**
     * 通知任务开始。
     *
     * @param context 上下文
     */
    private void fireStart(TaskContext context) {
        for (TaskListener listener : listeners) {
            try {
                listener.onStart(context);
            } catch (Throwable error) {
                log.warn("[asynctask] 开始回调异常 listener={} cause={}", listener, error.getMessage());
            }
        }
        publish(new TaskEvent(context.taskId(), context.taskTraceId(), TaskEventType.START, context.state(),
                0, 0, null, null, System.currentTimeMillis(), 0L));
    }

    /**
     * 通知本轮执行开始。
     *
     * @param context 上下文
     */
    private void fireExecute(TaskContext context) {
        for (TaskListener listener : listeners) {
            try {
                listener.onExecute(context);
            } catch (Throwable error) {
                log.warn("[asynctask] 执行回调异常 listener={} cause={}", listener, error.getMessage());
            }
        }
        publish(new TaskEvent(context.taskId(), context.taskTraceId(), TaskEventType.EXECUTE, context.state(),
                context.attempt(), -1, null, null, System.currentTimeMillis(), 0L));
    }

    /**
     * 构造任务实体。
     *
     * @param spec 规格
     * @return 任务
     */
    private Task newTask(TaskSpec spec) {
        String taskId = spec.taskId() != null ? spec.taskId() : nextId("t");
        String traceId = spec.taskTraceId() != null ? spec.taskTraceId() : nextId("tr");
        int depth = 1;
        if (spec.parentTaskId() != null) {
            Task parent = tasks.get(spec.parentTaskId());
            depth = parent == null ? 2 : parent.depth() + 1;
        }
        return new Task(taskId, traceId, spec.parentTaskId(), spec, depth);
    }

    /**
     * 生成标识。
     *
     * @param prefix 前缀
     * @return 标识
     */
    private String nextId(String prefix) {
        return prefix + '-' + Long.toHexString(System.currentTimeMillis()) + '-' + seq.incrementAndGet();
    }

    /**
     * 未终态原因。
     *
     * @param task     任务
     * @param fallback 兜底文案
     * @return 原因
     */
    private static String reasonOf(Task task, String fallback) {
        return task.error() == null ? fallback : task.error();
    }

    /**
     * 异常消息。
     *
     * @param error 异常
     * @return 文案
     */
    private static String messageOf(Throwable error) {
        if (error == null) {
            return "未知错误";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    /**
     * 检查是否已关闭。
     */
    private void ensureOpen() {
        if (closed) {
            throw new TaskRejectedException("任务引擎已关闭");
        }
    }
}
