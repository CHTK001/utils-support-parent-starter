# utils-support-asynctask-starter

异步任务执行底座：**状态机 + 任务链 + reactor 受理 + 虚拟线程执行 + 超时取消 + 重播冷却 + 过滤器链**。

它只回答一个问题：**一次任务怎么跑、跑到哪、能不能停**。何时触发（cron / 选主 / 错过补跑）属于调度器（`spring-support-job-starter`），不在本模块。

- 纯 Java，不依赖 Spring；装配层是 `spring-support-asynctask-starter`
- 包名 `com.chua.asynctask`（**不能**放进 `com.chua.common.support.task`，那是 `utils-support-common-starter` 的包，跨模块同包会触发 split-package 违规）
- 基线 `4.0.0.51`，JDK 25（record / 虚拟线程 / 模式匹配）

## 1. 与相邻模块的边界

| 模块 | 回答的问题 | 典型类 |
|---|---|---|
| **本模块** | 一次任务怎么跑、进度、取消 | `TaskEngine` / `TaskSpec` / `TaskContext` |
| `spring-support-job-starter` | 何时跑、谁跑、集群去重 | `@Job` / `JobOperator` / `JobLeaderLoop` |
| **本模块 `dispatch` 子包**（装配层注册 `dispatch` 处理器） | 派给哪个 worker 节点 | `TaskDispatchClient` / `TaskManager` / `DispatcherProvider` |
| `utils-support-datalake-*` | 数据从哪到哪（源→变换→汇） | `PipelineEngine` |

共同点是「有序过滤器 + 链式处理」；区别是本模块有**任务实例生命周期**（状态机、取消、重播、超时、任务链），datalake 没有。两者不互相依赖，业务侧要「任务里跑一条数据管道」时自行组合。

## 2. 状态机

```
CREATED ──► QUEUED ──► COOLING ──► RUNNING ──► SUCCEEDED
   │           │           │           │    ├─► FAILED
   │           │           │           │    ├─► TIMEOUT
   │           │           │           │    └─► CANCELLING ──► CANCELLED
   └───────────┴───────────┴───────────┴──────────────────────► CANCELLED
                                            └─► SKIPPED（互斥/冷却放弃）
```

- 迁移合法性集中在 `TaskStateMachine`，非法迁移抛 `IllegalTaskStateException`（不静默放行）
- **终态只写一次**：`Task.claimTerminal()` CAS，超时与成功同时到达时先到的赢
- `SKIPPED` 不计入失败率：互斥冲突、冷却放弃走这个终态

## 3. 执行模型

```
submit ──► Sinks.Many（受理队列，容量满即拒收）
              │  flatMap(concurrency = maxRunning)
              ▼
        虚拟线程顺序执行：准入 → 冷却 → 重播循环 → 终态 → 派生下一个
```

- **reactor 只做受理与异步边界**，业务链是顺序 Java（取消/超时/重播语义集中一处，不用在 operator 间推演）
- **超时自己 interrupt**：`Future.get(timeout)` + `cancel(true)`，`Mono.timeout` 只发信号不杀线程
- **名额先占后迁状态**：占不到直接失败，不落「幻影 PENDING」行
- **背压满即拒收**：`onConflict=REJECT` 抛 `TaskRejectedException`，任务不进台账

## 4. 任务规格（`TaskSpec`，record + Builder）

| 字段 | 语义 | 默认 |
|---|---|---|
| `handler` / `inlineHandler` | 注册名 或 内联实现（适配器/脚本用） | 二选一，必填 |
| `delay` | 延迟多久后才入队执行（时间轮调度，可取消） | 空 = 立即入队 |
| `at` | 绝对执行时刻（与 `delay` 互斥） | 空 = 不按时刻 |
| `timeout` | 单轮执行超时 | 空 = 不限（可被引擎默认值覆盖） |
| `coolDown` + `coolDownScope` | 两次执行之间的最小间隔；按任务或按处理器 | 不冷却；`TASK` |
| `exclusiveKey` + `onConflict` | 互斥键（**运行期**互斥）；冲突时 `SKIP` 或 `REJECT` | 不互斥；`SKIP` |
| `idempotencyKey` | 幂等键（跨**排队+冷却+运行**三态查重，完成后可重跑） | 空 = 不查重 |
| `handlerConcurrency` | 单处理器并发上限（按 `handlerName` 计数） | 0 = 只受全局名额约束 |
| `replay` | **重播**次数（计划内重复执行） | 1 |
| `replayOnFailure` | 某轮失败后是否继续后续轮次 | false |
| `nextTaskId` | 成功后自动派发的下一个任务 | 空 |
| `taskTraceId` / `parentTaskId` | 链路标识 / 父任务 | 空则新建 |
| `pipelineId` | 过滤器链标识 | `default` |
| `maxDepth` | 任务链最大深度（防环） | 32 |

> **重播 ≠ 重试**：重播是计划内重复（埋点、补偿、幂等验证）；失败补救由调度器决定是否再提交新任务。

## 5. `TaskContext`：一个任务一份

```java
String taskId();  String taskTraceId();  int attempt();  TaskState state();
String param();                       // 业务参数原文
<T> T attribute(String key);          // 过滤器之间传递数据
void progress(int percent, String phase);            // 节流 4 帧/秒
void log(String line);
boolean isCancelled();  void throwIfCancelled();      // 协作式取消
TaskResult result();  void result(TaskResult r);      // 过滤器可改写结果
TaskRef next(TaskSpec spec);                          // 派生后续任务
```

**必须走链上的数据，不能放 ThreadLocal**：执行发生在虚拟线程，线程会切换。过滤器、处理器、监听器拿到的是**同一个引用**（有断言守着）。

## 6. 过滤器链（`TaskFilter`）

```java
public interface TaskFilter {
    default String name();
    int order();                                        // 越小越先
    default boolean supports(TaskContext ctx) { return true; }
    default void before(TaskContext ctx) {}
    void doFilter(TaskContext ctx, TaskChain chain) throws Exception;   // 不调 chain = 短路
    default void after(TaskContext ctx) {}
    default boolean onError(TaskContext ctx, Throwable e) { return false; }
}
```

与 Servlet Filter 同构：**引擎调 `doFilter(ctx, chain)`，过滤器内决定是否继续**。`before/after` 是附加钩子。

```java
engine.registerPipeline(new TaskPipeline("default", List.of(metrics, auth, paramCheck), true));
```

## 7. 事件

`TaskEvent`（`START / EXECUTE / PROGRESS / LOG / COMPLETE`）经 `engine.events()` 输出（多订阅者，慢订阅者丢帧不阻塞执行），同时回调 `TaskListener`。SSE / Socket / Spring 事件都在装配层，不在本层。

## 8. 最小用法

```java
TaskEngine engine = new DefaultTaskEngine(new TaskEngineSetting().maxRunning(16).queueCapacity(1024));

engine.register(new TaskHandler() {
    public String name() { return "export-orders"; }
    public TaskResult execute(TaskContext ctx) {
        ctx.progress(10, "query");
        // ... 业务
        return TaskResult.ok("done");
    }
});

// 异步受理
TaskRef ref = engine.submit(TaskSpec.builder("export-orders")
        .param("{\"month\":\"2026-12\"}")
        .timeout(Duration.ofMinutes(5))
        .exclusiveKey("export")     // 上一轮没跑完就跳过
        .replay(1)
        .build());

// 同步执行（调度器适配用，调用方须已在工作线程上）
TaskResult result = engine.run(TaskSpec.builder("export-orders").build());

// 取消
engine.cancel(ref.taskId());
```

## 9. 脚本任务

任务正文可以不写 Java，直接给一段脚本：

```java
engine.run(TaskSpec.builder("script:groovy")
        .script("groovy", "log.accept('hi'); return [success: true, payload: 'ok']")
        .build());
```

- 引擎经仓库公共 SPI `ScriptProvider` 解析（`ScriptFlow.resolve(engine)`），**本模块不依赖任何脚本引擎**；宿主要装对应 starter（如 `utils-support-groovy-starter`）才有该引擎
- 可用引擎：`ScriptTaskHandler.engines()`（**返回大写**，`getExtension` 大小写不敏感）
- 脚本可见变量：`task`（`TaskContext`）、`param`、`progress`（`(int,String)` 的 Consumer）、`log`（`String` 的 Consumer）、`cancelled`（BooleanSupplier）；Groovy 里用 `log.accept("x")` / `progress.accept(50, "p")`
- 返回值：`null`/`true` = 成功；`false` = 失败；`TaskResult` 原样采用；`Map` 取 `success/message/payload`；其它当 payload
- 正文按 SHA-256 落临时文件复用同一路径，才能命中引擎的编译缓存
- **脚本任务不可重启恢复**：台账只存 handler 名（`script:groovy`），正文不落库

## 10. 台账（可选持久化）

`engine.setStore(TaskStore)` 后：受理即落、终态即更新、`stored(id)` / `storedRecent(state, n)` 可查历史；
`resume(snapshot)` 按原 taskId / 链路 / 参数重新入队（处理器未注册则跳过并告警）。
不接台账时完成记录只在内存里按 `retainCompleted` 淘汰。

默认实现 `InMemoryTaskStore`；跨重启查询用装配层的 `MybatisTaskStore`（`sys_async_task`）。

## 11. 指标

`engine.metrics()` 返回线程安全的 `TaskMetrics`：按处理器记录总次数 / 成功 / 失败（含超时）/ 取消跳过，耗时保留最近 256 个样本算 avg / p50 / p95 / p99 与成功率。终态落库时记录（`costMs` 取任务全程耗时，含重播）。端点 `GET /v2/asynctask/metrics`。

## 12. 事件续传

`TaskEvent` 带全局单调 `seq`；`engine.eventsSince(taskId, after)` 返回该任务在 `after` 之后的帧（每任务环形保留最近 200 帧）。SSE 端点 `?lastEventId=<seq>` 据此补发。

## 13. 配置（core 由装配层绑定）

| 项 | 默认 | 说明 |
|---|---|---|
| `maxRunning` | 16 | 全局并发（准入信号量） |
| `queueCapacity` | 1024 | 受理队列容量，溢出即拒收 |
| `defaultTimeout` | 空 | 任务未声明超时时的兜底 |
| `retainCompleted` | 1000 | 完成记录保留条数（超限淘汰最旧） |
| `nodeId` | `local` | 节点标识 |

## 14. 已知边界
- **单机**：不做跨实例去重，多实例想「同一任务只跑一次」用 job 的选主。
- **进度帧不持久化**：只在内存，重启后只能拿到终态。
- **重试未内建**：失败补救由上层决定（job 的 `failRetry` 语义留在了 job）。
- **冷却不复用 `CooldownGate`**：那个原语按失败次数套退避且全局一个 base/max，任务冷却是「计划内固定节拍、每个任务自带时长」，复用会逼调用方为每个时长建一个门。

## 15. 任务分发（`dispatch`）

把一次任务交给任务分发框架（本机或远端 worker）执行，结果回传到本任务。

```java
engine.run(TaskSpec.builder("dispatch")
        .param("""
            {"taskType":"image.generate","payload":"{\\"prompt\\":\\"cat\\"}",
             "targetNodeId":"worker-1","waitTimeoutMs":60000}
            """)
        .build());
```

- 契约：`TaskDispatchRequest` / `TaskDispatchResult` / `TaskDispatchClient`；实现 `LocalTaskDispatchClient`（本机）、`HttpTaskDispatchClient`（远端 HTTP）、`RoutingTaskDispatchClient`（按目标二选一）
- 工作端执行器仍是 `com.chua.common.support.taskdistribution.spi.TaskExecutor`，按 `taskType` 选择；**缺执行器时任务立即失败**并回传「未找到任务执行器」
- 路由：`remote=false`（默认）且无 `targetNodeId`/`tags` → 只走本机；显式目标、标签或 `remote=true` 才选远端。**远端不可用不静默回落本机**
- 工作端发现：静态 `plugin.taskdistribution.nodes[]`；装了 `spring-support-scatter-starter` 时由装配层的 `ScatterNodeSynchronizer` 把 scatter 成员表里的 `protocol=http` 业务端点同步进 `NodeTable`（`serverId` 即 `targetNodeId`，端口是 `server.port`），本机与 tcp/udp 组网条目跳过
- 远端协议：`POST /v2/taskdistribution/task/submit` + `GET /v2/taskdistribution/task/{id}`；配置 `plugin.taskdistribution.token` 时需 `X-Task-Token`
- 装配层 `spring-support-asynctask-starter` 在 `plugin.taskdistribution.enabled`（缺省 true）下注册 `dispatch` 处理器，并用 `TaskExecutorDispatcherListener` 把派发器接到执行器；不需要任务分发的宿主显式关闭
- 配置：`plugin.taskdistribution.nodes[]`（node-id/host/port/tags/weight）、`token`、`connect-timeout-ms`；节点每 20s 重登记（心跳超时 60s）
- 验收：`temp/asynctask-context-probe/TaskDistributionContextProbe`（12/12）与 `temp/asynctask-dispatch-probe/HttpDispatchProbe`（7/7）
