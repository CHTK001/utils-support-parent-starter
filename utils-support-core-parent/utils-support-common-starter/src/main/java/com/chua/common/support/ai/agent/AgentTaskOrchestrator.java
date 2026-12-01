package com.chua.common.support.ai.agent;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.ChatCall;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.utils.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;
import reactor.core.Disposable;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * 使用已绑定的子 Agent 客户端执行确定性的串行或并行任务。
 *
 * <p>调用方绑定的客户端可以包装任意 Agent 实现；本类不选择模型或运行时，
 * 不替换子 Agent 配置，也不拥有客户端的关闭权。并行完成步骤即时输出，
 * 最终正文和用量始终按子定义顺序聚合。取消会调用每个在途请求的
 * {@link ChatCall#cancel()}，传输层应在该对象登记取消动作。</p>
 */
public final class AgentTaskOrchestrator {

    /** 单次扇出最多同时执行的子任务数。 */
    public static final int MAX_CONCURRENCY = 4;

    /** 外部取消与父级预算的检查间隔。 */
    private static final Duration STATE_POLL_INTERVAL = Duration.ofMillis(100);

    /** 原生 Agent 编排没有额外父级策略，子 Agent 自行实施自己的控制。 */
    private static final Agent PASSIVE_OWNER = input -> {
        throw new UnsupportedOperationException("编排上下文不能直接运行");
    };

    /** 禁止实例化无状态入口。 */
    private AgentTaskOrchestrator() {
    }

    /**
     * 判断是否属于确定性子任务编排模式。
     *
     * @param mode 运行模式
     * @return PIPELINE 或 FAN_OUT 时为 true
     */
    public static boolean supports(AgentMode mode) {
        return mode == AgentMode.PIPELINE || mode == AgentMode.FAN_OUT;
    }

    /**
     * 执行完整编排；子调用失败、取消或等待审批时明确抛出异常，不继续后续步骤。
     *
     * @param owner 父 Agent，提供内容护栏、取消和预算配置
     * @param mode PIPELINE 或 FAN_OUT
     * @param input 用户输入
     * @param definitions 按执行顺序排列的子定义
     * @param clients 已绑定的子客户端，必须按子定义标识存在
     * @return 聚合结果，含各子输出与真实上报的用量
     */
    public static AgentResponse run(Agent owner, AgentMode mode, String input,
                                    List<AgentDefinition> definitions, Map<String, ChatClient> clients) {
        Execution execution = new Execution(owner, mode, input, definitions, clients);
        execution.events().blockLast();
        return AgentResponse.builder().output(execution.output()).mode(mode.name())
                .usage(execution.usage()).metadata(execution.metadata()).build();
    }

    /**
     * 流式执行编排，逐步输出开始、轨迹和完成结果，最后输出有序聚合正文。
     *
     * @param owner 父 Agent
     * @param mode PIPELINE 或 FAN_OUT
     * @param input 用户输入
     * @param definitions 有序子定义
     * @param clients 已绑定的子客户端
     * @return 冷事件流，每次订阅执行一次编排；取消订阅会取消在途子调用
     */
    public static Flux<AgentStreamEvent> runStream(Agent owner, AgentMode mode, String input,
                                                  List<AgentDefinition> definitions,
                                                  Map<String, ChatClient> clients) {
        return withErrorEvent(Flux.defer(() -> new Execution(owner, mode, input, definitions, clients).events()));
    }

    /**
     * 通过同一个任务内核执行原生 Agent 编排，保留自定义聚合器与历史响应模式名。
     *
     * @param request 有序子 Agent 及聚合配置
     * @return 所有子任务成功后的聚合结果
     */
    public static AgentResponse run(AgentOrchestrationRequest request) {
        Execution execution = new Execution(java.util.Objects.requireNonNull(request, "request"));
        execution.events().blockLast();
        return AgentResponse.builder().output(execution.output()).mode("ORCHESTRATE_" + request.mode().name())
                .usage(execution.usage()).metadata(execution.metadata()).build();
    }

    /**
     * 原生 Agent 编排的冷事件流，正文仅在有序聚合后输出一次。
     *
     * @param request 有序子 Agent 及聚合配置
     * @return 子步骤事件及唯一最终完成；异常转为 ERROR
     */
    public static Flux<AgentStreamEvent> runStream(AgentOrchestrationRequest request) {
        java.util.Objects.requireNonNull(request, "request");
        return withErrorEvent(Flux.defer(() -> new Execution(request).events()));
    }

    /**
     * 将流终止错误表示为统一事件；错误之前内核已经取消全部在途调用。
     * @param events 原事件流
     * @return 带错误事件的流
     */
    private static Flux<AgentStreamEvent> withErrorEvent(Flux<AgentStreamEvent> events) {
        return events.onErrorResume(error -> Flux.just(AgentStreamEvent.builder()
                .type(AgentStreamEvent.Type.ERROR).agentId("orchestrator")
                .toolOutput(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage())
                .timestamp(System.currentTimeMillis()).build()));
    }

    /**
     * 每次运行独占的编排上下文，任务之间只共享线程安全的预算计数。
     */
    private static final class Execution {
        /** 父 Agent 的配置与运行控制。 */
        private final Agent owner;
        /** 编排模式。 */
        private final AgentMode mode;
        /** 经父级内容护栏检查后的初始输入。 */
        private final String input;
        /** 不依赖客户端映射顺序的任务快照。 */
        private final List<Task> tasks;
        /** 按声明顺序保存的成功结果，每个槽位只有所属任务写入。 */
        private final TaskResult[] results;
        /** 父级预算使用独立计数器。 */
        private final AgentBudgetTracker tracker;
        /** 聚合器接收声明顺序的不可变输出快照。 */
        private final Function<List<String>, String> aggregator;
        /** 已发起且尚未成功结束的请求，外部停止时直接取消传输。 */
        private final Set<ChatCall> activeCalls = ConcurrentHashMap.newKeySet();
        /** 即使调用注册晚于停止信号，也不能继续发起传输。 */
        private final AtomicBoolean stopped = new AtomicBoolean();
        /** 最终聚合结果只计算一次，避免有副作用的自定义聚合器重复执行。 */
        private String aggregatedOutput;
        /** 聚合器结果允许为空，故需独立记录是否已经计算。 */
        private boolean aggregated;
        /** 运行开始时间。 */
        private final long startedAt = System.currentTimeMillis();

        /**
         * 在任何子调用之前校验所有绑定，避免执行一半才发现缺失的子客户端。
         *
         * @param owner 父 Agent
         * @param mode 编排模式
         * @param input 初始输入
         * @param definitions 子定义
         * @param clients 已绑定客户端
         */
        private Execution(Agent owner, AgentMode mode, String input, List<AgentDefinition> definitions,
                          Map<String, ChatClient> clients) {
            if (owner == null || !supports(mode)) {
                throw new IllegalArgumentException("需要父 Agent 及 PIPELINE/FAN_OUT 模式");
            }
            if (definitions == null || definitions.isEmpty() || clients == null) {
                throw new IllegalArgumentException("编排至少需要一个已绑定的子 Agent");
            }
            this.owner = owner;
            this.mode = mode;
            UnaryOperator<Runnable> context = java.util.Objects.requireNonNull(owner.captureExecutionContext(), "execution context");
            this.aggregator = null;
            this.tracker = new SimpleAgentBudgetTracker(owner.budget());
            this.input = guard(input == null ? "" : input, AgentContentKind.USER_INPUT);
            this.tasks = new ArrayList<>(definitions.size());
            Set<String> ids = new HashSet<>();
            Set<ChatClient> identities = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (AgentDefinition definition : definitions) {
                String id = definition == null ? null : definition.getId();
                if (StringUtils.isBlank(id) || !ids.add(id)) {
                    throw new IllegalArgumentException("子 Agent 标识不能为空或重复");
                }
                ChatClient client = clients.get(id);
                if (client == null) {
                    throw new IllegalArgumentException("子 Agent 未绑定独立客户端: " + id);
                }
                if (mode == AgentMode.FAN_OUT && !identities.add(client)) {
                    throw new IllegalArgumentException("并行子 Agent 不能复用同一可变客户端实例: " + id);
                }
                tasks.add(new Task(tasks.size(), id, client, null, context));
            }
            this.results = new TaskResult[tasks.size()];
            AgentLoopGuard loopGuard = owner.loopGuard();
            if (loopGuard != null) {
                loopGuard.reset();
            }
            checkState();
        }

        /**
         * 为原生 Agent 建立任务适配，所有身份上下文都在调用线程捕获。
         * @param request 已校验的编排请求
         */
        private Execution(AgentOrchestrationRequest request) {
            this.owner = PASSIVE_OWNER;
            this.mode = request.mode() == AgentOrchestrationRequest.Mode.PIPELINE
                    ? AgentMode.PIPELINE : AgentMode.FAN_OUT;
            this.aggregator = request.aggregator();
            this.tracker = new SimpleAgentBudgetTracker(null);
            this.input = request.input() == null ? "" : request.input();
            this.tasks = new ArrayList<>(request.agents().size());
            Set<Agent> identities = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Agent agent : request.agents()) {
                if (agent == null) {
                    throw new IllegalArgumentException("编排子 Agent 不能为空");
                }
                if (mode == AgentMode.FAN_OUT && !identities.add(agent)) {
                    throw new IllegalArgumentException("并行编排不能复用同一 Agent 实例");
                }
                int index = tasks.size();
                AgentDefinition definition = agent.getDefinition();
                String id = definition == null || StringUtils.isBlank(definition.getId())
                        ? "agent-" + (index + 1) : definition.getId();
                tasks.add(new Task(index, id, null, agent,
                        java.util.Objects.requireNonNull(agent.captureExecutionContext(), "execution context")));
            }
            this.results = new TaskResult[tasks.size()];
        }

        /**
         * 创建有界并发、支持外部取消的任务事件流。
         *
         * @return 任务事件与最终完成事件
         */
        private Flux<AgentStreamEvent> events() {
            AtomicReference<String> pipelineInput = new AtomicReference<>(input);
            Flux<AgentStreamEvent> steps = mode == AgentMode.PIPELINE
                    ? Flux.fromIterable(tasks).concatMap(task -> invoke(task, pipelineInput.get())
                        .doOnComplete(() -> pipelineInput.set(results[task.index()].output())), 1)
                    : Flux.fromIterable(tasks).flatMap(task -> invoke(task, input), MAX_CONCURRENCY, 1);
            Flux<Long> stateMonitor = Flux.interval(STATE_POLL_INTERVAL)
                    .doOnNext(ignored -> checkState()).filter(ignored -> false);
            return steps.takeUntilOther(stateMonitor)
                    .concatWith(Flux.defer(() -> {
                        checkState();
                        return Flux.just(AgentStreamEvent.reasoningDelta("orchestrator", output()),
                                AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                                        .agentId("orchestrator").toolOutput(output()).usage(usage())
                                        .timestamp(System.currentTimeMillis()).build());
                    }))
                    .doOnCancel(this::cancelAll)
                    .doOnError(ignored -> cancelAll())
                    .doFinally(ignored -> cancelAll());
        }

        /**
         * 将子客户端生命周期转换为任务事件，保留错误并取消底层调用。
         *
         * @param task 子任务
         * @param taskInput 前序输出或初始输入
         * @return 子任务完成前的事件
         */
        private Flux<AgentStreamEvent> invoke(Task task, String taskInput) {
            return Flux.<AgentStreamEvent>create(sink -> task.context().apply(() -> {
                checkState();
                StringBuilder text = new StringBuilder();
                AtomicReference<AiUsage> reportedUsage = new AtomicReference<>();
                AtomicBoolean receivedStop = new AtomicBoolean();
                AtomicBoolean finished = new AtomicBoolean();
                ChatCall call = new ChatCall(task.client(), ignored -> { });
                activeCalls.add(call);
                sink.onCancel(call::cancel);
                sink.onDispose(() -> {
                    if (!call.isFinished()) {
                        call.cancel();
                    }
                    activeCalls.remove(call);
                });
                if (stopped.get() || sink.isCancelled()) {
                    call.cancel();
                    activeCalls.remove(call);
                    return;
                }
                sink.next(AgentStreamEvent.builder().type(AgentStreamEvent.Type.TOOL_START)
                        .agentId(task.id()).toolName("delegate_" + task.id()).toolInput(taskInput)
                        .timestamp(System.currentTimeMillis()).build());
                Runnable complete = task.context().apply(() -> {
                    if (call.isFinished() || !finished.compareAndSet(false, true) || sink.isCancelled()) {
                        return;
                    }
                    try {
                        if (task.client() != null && !receivedStop.get()) {
                            throw new IllegalStateException("子 Agent 客户端结束时缺少 STOP 响应");
                        }
                        checkState();
                        String output = guard(text.toString(), AgentContentKind.MODEL_OUTPUT);
                        AiUsage usage = reportedUsage.get();
                        recordUsage(usage);
                        tracker.recordToolCall();
                        results[task.index()] = new TaskResult(output, usage);
                        sink.next(AgentStreamEvent.builder().type(AgentStreamEvent.Type.TOOL_RESULT)
                                .agentId(task.id()).toolName("delegate_" + task.id()).toolOutput(output)
                                .usage(usage).timestamp(System.currentTimeMillis()).build());
                        call.close();
                        activeCalls.remove(call);
                        sink.complete();
                    } catch (RuntimeException error) {
                        call.cancel();
                        activeCalls.remove(call);
                        sink.error(error);
                    }
                });
                java.util.function.Consumer<Throwable> fail = error -> task.context().apply(() -> {
                    if (finished.compareAndSet(false, true)) {
                        call.cancel();
                        activeCalls.remove(call);
                        sink.error(new IllegalStateException("子 Agent " + task.id() + " 执行失败: "
                                + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()), error));
                    }
                }).run();
                try {
                    if (call.isFinished() || stopped.get() || sink.isCancelled()) {
                        return;
                    }
                    if (task.agent() != null) {
                        invokeAgent(task, taskInput, sink, text, reportedUsage, call, complete, fail);
                        return;
                    }
                    task.client().chat(taskInput, response -> task.context().apply(() -> {
                        if (response == null || call.isFinished() || finished.get() || sink.isCancelled()) {
                            return;
                        }
                        if (response.getConfirmationRequest() != null) {
                            fail.accept(new IllegalStateException("子 Agent 等待人工审批，编排已停止；请通过业务审批入口恢复该子 Agent"));
                            return;
                        }
                        if (response.getState() == ChatResponse.State.ERROR) {
                            fail.accept(new IllegalStateException(StringUtils.defaultString(response.getErrorMessage(), "子调用失败")));
                            return;
                        }
                        if (response.getTrace() != null) {
                            sink.next(AgentStreamEvent.trace(response.getTrace()));
                        }
                        if (response.getState() == ChatResponse.State.STREAMING && response.getContent() != null) {
                            text.append(response.getContent());
                        }
                        if (response.getState() == ChatResponse.State.STOP) {
                            receivedStop.set(true);
                            if (response.getFullContent() != null) {
                                text.setLength(0);
                                text.append(response.getFullContent());
                            }
                            reportedUsage.set(response.getUsage());
                        }
                    }).run(), complete, fail, call);
                } catch (RuntimeException error) {
                    fail.accept(error);
                }
            }).run(), FluxSink.OverflowStrategy.BUFFER).subscribeOn(Schedulers.boundedElastic());
        }

        /**
         * 原生 Agent 的传输适配；正文留给聚合器，进度事件即时转发。
         * @param task 子任务
         * @param input 子输入
         * @param sink 编排步骤事件出口
         * @param text 正文累积器
         * @param reportedUsage 子任务终态用量
         * @param call 统一取消生命周期
         * @param complete 成功回调
         * @param fail 失败回调
         */
        private void invokeAgent(Task task, String input, FluxSink<AgentStreamEvent> sink, StringBuilder text,
                                 AtomicReference<AiUsage> reportedUsage, ChatCall call, Runnable complete,
                                 java.util.function.Consumer<Throwable> fail) {
            Disposable.Swap subscription = reactor.core.Disposables.swap();
            AtomicBoolean completed = new AtomicBoolean();
            call.onCancel(() -> task.context().apply(() -> {
                subscription.dispose();
                task.agent().interrupt();
            }).run());
            if (call.isFinished() || stopped.get() || sink.isCancelled()) {
                return;
            }
            reactor.core.publisher.BaseSubscriber<AgentStreamEvent> subscriber =
                    new reactor.core.publisher.BaseSubscriber<>() {
                        @Override
                        protected void hookOnNext(AgentStreamEvent event) {
                            task.context().apply(() -> {
                                if (call.isFinished() || sink.isCancelled()) {
                                    return;
                                }
                                if (event == null || event.getType() == null) {
                                    fail.accept(new IllegalStateException("子 Agent 产生了无效事件"));
                                    return;
                                }
                                switch (event.getType()) {
                                    case ERROR -> fail.accept(new IllegalStateException(
                                            StringUtils.defaultString(event.getToolOutput(), "子调用失败")));
                                    case CONFIRMATION_REQUEST, QUESTION_REQUEST -> fail.accept(new IllegalStateException(
                                            "子 Agent 等待人工审批或回答，编排已停止；请通过业务入口恢复该子 Agent"));
                                    case REASONING_DELTA -> {
                                        if (event.getDelta() != null) {
                                            text.append(event.getDelta());
                                        }
                                    }
                                    case COMPLETE -> {
                                        if (!completed.compareAndSet(false, true)) {
                                            fail.accept(new IllegalStateException("子 Agent 重复完成"));
                                            return;
                                        }
                                        if (event.getToolOutput() != null) {
                                            text.setLength(0);
                                            text.append(event.getToolOutput());
                                        }
                                        reportedUsage.set(event.getUsage());
                                    }
                                    default -> sink.next(event);
                                }
                            }).run();
                        }

                        @Override
                        protected void hookOnError(Throwable error) {
                            fail.accept(error);
                        }

                        @Override
                        protected void hookOnComplete() {
                            if (!completed.get()) {
                                fail.accept(new IllegalStateException("子 Agent 事件流结束时缺少完成事件"));
                            } else {
                                complete.run();
                            }
                        }
                    };
            subscription.update(subscriber);
            if (call.isFinished() || stopped.get() || sink.isCancelled()) {
                return;
            }
            Flux<AgentStreamEvent> events = task.agent().runStream(input);
            if (events == null) {
                fail.accept(new IllegalStateException("子 Agent 没有返回事件流"));
                return;
            }
            if (!call.isFinished() && !stopped.get() && !sink.isCancelled()) {
                events.subscribe(subscriber);
            }
        }

        /** 先停止传输，再向调用方报告错误或取消；借用客户端保持打开。 */
        private void cancelAll() {
            if (!stopped.compareAndSet(false, true)) {
                return;
            }
            for (ChatCall call : activeCalls) {
                call.cancel();
            }
            activeCalls.clear();
        }

        /** 检查取消、主动中断与父级预算，失败立即停止继续调度。 */
        private void checkState() {
            AgentCancellationToken token = owner.cancellationToken();
            if (token != null && token.isCancelled()) {
                throw new AgentCancelledException(token.reason());
            }
            AgentLoopGuard loopGuard = owner.loopGuard();
            if (Thread.currentThread().isInterrupted() || loopGuard != null && loopGuard.isInterrupted()) {
                throw new AgentCancelledException("编排已被中断");
            }
            if (tracker.isExceeded()) {
                throw new IllegalStateException("Agent 编排预算已超限: " + tracker.violationReason());
            }
        }

        /**
         * 通过父级内容护栏检查输入、前序输出与最终展示文本。
         *
         * @param content 原始内容
         * @param kind 内容边界
         * @return 护栏允许或脱敏后的文本
         */
        private String guard(String content, AgentContentKind kind) {
            AgentContentGuard guard = owner.contentGuard();
            if (guard == null) {
                return content;
            }
            AgentContentVerdict verdict = guard.inspect(new AgentContentRequest(kind, "orchestrator", null, content, null));
            if (verdict == null || verdict.action() == AgentContentVerdict.Action.BLOCK) {
                throw new IllegalStateException("编排内容被父 Agent 内容护栏拦截");
            }
            return verdict.content() == null ? content : verdict.content();
        }

        /**
         * 记录子调用实际上报的 Token 与费用，未知用量不伪造为已知消耗。
         *
         * @param usage 实际用量，可为 null
         */
        private void recordUsage(AiUsage usage) {
            if (usage == null) {
                return;
            }
            tracker.recordTokens(usage.getInputTokens() == null ? 0 : usage.getInputTokens(),
                    usage.getOutputTokens() == null ? 0 : usage.getOutputTokens());
            if (usage.getTotalCost() != null && usage.getTotalCost().signum() > 0) {
                tracker.recordCost(usage.getTotalCost().movePointRight(6).min(BigDecimal.valueOf(Long.MAX_VALUE)).longValue());
            }
        }

        /**
         * 按声明顺序形成最终正文，串行模式只返回最后一步输出。
         *
         * @return 聚合正文
         */
        private String output() {
            if (aggregated) {
                return aggregatedOutput;
            }
            List<String> outputs = new ArrayList<>(results.length);
            for (TaskResult result : results) {
                outputs.add(result.output());
            }
            String output = aggregator != null ? aggregator.apply(List.copyOf(outputs))
                    : mode == AgentMode.PIPELINE ? outputs.getLast() : String.join("\n\n", outputs);
            aggregatedOutput = guard(output == null ? "" : output, AgentContentKind.MODEL_OUTPUT);
            aggregated = true;
            return aggregatedOutput;
        }

        /**
         * 汇总已知用量，不把多币种费用相加为单一币种。
         *
         * @return 聚合用量，子调用全未上报时为 null
         */
        private AiUsage usage() {
            boolean known = false;
            String currency = null;
            boolean mixedCurrency = false;
            BigDecimal cost = BigDecimal.ZERO;
            boolean knownCost = false;
            for (TaskResult result : results) {
                if (result == null || result.usage() == null) {
                    continue;
                }
                AiUsage usage = result.usage();
                known = true;
                if (usage.getTotalCost() != null) {
                    if (knownCost && !java.util.Objects.equals(currency, usage.getCurrency())) {
                        mixedCurrency = true;
                    }
                    knownCost = true;
                    currency = usage.getCurrency();
                    cost = cost.add(usage.getTotalCost());
                }
            }
            return !known ? null : AiUsage.builder()
                    .inputTokens((int) Math.min(Integer.MAX_VALUE, tracker.usedInputTokens()))
                    .outputTokens((int) Math.min(Integer.MAX_VALUE, tracker.usedOutputTokens()))
                    .totalTokens((int) Math.min(Integer.MAX_VALUE, tracker.usedTotalTokens()))
                    .totalCost(knownCost && !mixedCurrency ? cost : null)
                    .currency(mixedCurrency ? null : currency)
                    .startTime(startedAt).durationMillis(System.currentTimeMillis() - startedAt).build();
        }

        /**
         * 保留声明顺序与每步输出，供调用方排查编排过程。
         *
         * @return 聚合元信息
         */
        private Map<String, Object> metadata() {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("orchestration.mode", mode.name());
            metadata.put("orchestration.agentCount", tasks.size());
            metadata.put("orchestration.agentIds", tasks.stream().map(Task::id).toList());
            metadata.put("orchestration.outputs", java.util.Arrays.stream(results).map(TaskResult::output).toList());
            metadata.put("orchestration.maxConcurrency", mode == AgentMode.PIPELINE ? 1 : MAX_CONCURRENCY);
            return metadata;
        }
    }

    /**
     * 已绑定的不可变子任务快照。
     *
     * @param index 声明顺序
     * @param id 子 Agent 标识
     * @param client 该子 Agent 的已绑定客户端
     * @param agent 原生 Agent，只有一种传输适配非空
     * @param context 在调用线程捕获的任务包装器
     */
    private record Task(int index, String id, ChatClient client, Agent agent, UnaryOperator<Runnable> context) {
    }

    /**
     * 单个子调用的成功结果。
     *
     * @param output 经内容护栏处理的正文
     * @param usage 实际上报的用量
     */
    private record TaskResult(String output, AiUsage usage) {
    }
}
