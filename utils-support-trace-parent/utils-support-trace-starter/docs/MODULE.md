模块：utils-support-trace-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent/utils-support-trace-starter｜构建：pom.xml｜最后更新：2026-12-16

# utils-support-trace-starter

## 1. 模块说明

- 定位：**链路追踪门户**，给框架与业务提供全局唯一 `traceId`、线程上下文与跨进程传递；数据来源可插拔。
- 依赖方向：`spring-*` / 上层 utils → 本模块 → `utils-support-common-starter`（`ServiceProvider`、`@Spi`、`Wraps`）+ `slf4j-api`。
- 边界：不采集日志、不落库、不导出 APM 数据（那分别归 logger / APM 模块）；不感知 Spring。
- 装配入口：SPI 索引 `META-INF/extensions/{TraceSource,TraceParser,TraceConverter,TraceIdGenerator,ThreadTraceHook}`；门面 `TraceFlow` 是唯一静态入口。
- 协作契约：`ThreadTraceHook`（common 定义，本模块实现，供 `ThreadFlow` 透传）；`TraceContextSnapshot`（只读三元组，日志写入方消费）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| 全局唯一 traceId（32 hex）+ spanId（16 hex） | 支持 | `DefaultTraceIdGenerator`；`TraceFlowPortalTest` 唯一性/格式断言 |
| 线程上下文绑定与作用域还原 | 支持 | `TraceContextHolder` / `TraceFlow.attach,detach,run,supply,wrap` |
| 子节点派生（沿用 traceId、记录 parentSpanId） | 支持 | `TraceContext.child`；`TraceFlowPortalTest` |
| W3C `traceparent` 写/读 | 支持 | `injectHeader`/`inject`/`extract` + `W3cTraceParser` |
| KV（`traceId=..;spanId=..`）与 SkyWalking 日志形态解析 | 支持 | `KeyValueTraceParser` / `SkywalkingTraceParser`；门户测试三类载体 |
| 标识转化（hex 归一、base64 往返、未注册回落恒等） | 支持 | `HexTraceConverter` / `Base64TraceConverter` / `IdentityTraceConverter` |
| 按名发现来源与优先级选取 | 支持 | `sources()` / `source()` / `fromSource()`；`TraceFlowPortalTest` |
| `ThreadFlow` 链路透传（提交线程捕获 → 执行线程绑定 → 结束解除） | 支持 | `ThreadTraceHookBridge` + `ThreadFlowPortalTest`/`TraceFlowPortalTest` |
| 采样决策 | 降级 | 只透出 `sampled` 标志（W3C 末字节/上游上下文），不在本模块做采样率决策 |
| 日志落盘与查询 | 不支持 | 设计排除：归 `spring-support-logger-starter` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `TraceSource` | flow / local | `TraceFlowSource` | 本模块 | 支持 | `META-INF/extensions/com.chua.common.support.trace.TraceSource` |
| `TraceParser` | w3c / traceparent | `W3cTraceParser` | 本模块 | 支持 | 索引登记 + 门户测试 |
| `TraceParser` | key-value / kv | `KeyValueTraceParser` | 本模块 | 支持 | 索引登记 + 门户测试 |
| `TraceParser` | skywalking / sw | `SkywalkingTraceParser` | 本模块 | 支持 | 索引登记 + 门户测试（含 `segmentId=` 不误命中） |
| `TraceConverter` | hex / default | `HexTraceConverter` | 本模块 | 支持 | 索引登记 + 门户测试 |
| `TraceConverter` | base64 / skywalking / sw | `Base64TraceConverter` | 本模块 | 支持 | 索引登记 + 门户测试 |
| `TraceIdGenerator` | default | `DefaultTraceIdGenerator` | 本模块 | 支持 | 索引登记 + 门户测试 |
| `ThreadTraceHook`（消费 common 契约） | trace | `ThreadTraceHookBridge` | 本模块 | 支持 | `META-INF/extensions/com.chua.common.support.concurrent.threadflow.ThreadTraceHook`；`ThreadFlow` 经 `ServiceProvider.getPriority()` 取用 |
| `TraceSource`（外部） | mdc / arthas / skywalking / opentelemetry | 各 `trace-*` 模块 | utils-support-trace-parent | 未实测 | 索引齐；活动上下文依赖宿主装配对应 Agent/SDK，本机未实测 |

## 4. 任务：已完成

- ~~门户落地：`TraceFlow` / `TraceContext` / `TraceContextHolder` / `TraceIdGenerator` / `TraceContextSnapshot`（自 common 下沉）~~（2026-12-16，证据：`mvn -o -q compile` EXIT=0，`TraceFlowPortalTest` 9/9）
- ~~三类解析器 + 两个转化器 + 默认生成器 + `flow` 来源与 SPI 索引~~（2026-12-16，证据：`TraceFlowPortalTest` 覆盖载体解析/转化往返/来源发现）
- ~~`ThreadTraceHookBridge`：`ThreadFlow` 任务跨线程继承链路，`trace(false)` 可关~~（2026-12-16，证据：`TraceFlowPortalTest.threadFlowTasksInheritTraceAndCanOptOut`、`ThreadFlowPortalTest` 38/38 无回归）
- ~~修复 `SkywalkingTraceParser` 把 `segmentId=` 误判为 `TID=`~~（2026-12-16，证据：9/9 由 8/9 转绿）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 采样率策略（概率采样/父级采样继承）未实现：当前只透传 `sampled` 标志，需要时新增 SPI，不在 `TraceFlow` 里硬编码。
- `TraceParser` 的 HTTP 头名可配置化未做（当前固定 `traceparent`）。

## 7. 上下文说明（大任务后必更新）

- 唯一入口 `TraceFlow`（静态门面）；**不要 new 实现类**，按名走 SPI。
- `attach` 会写入所有可写来源，`detach` 清所有来源；`run/supply/wrap` 自动还原，池化线程必须用它们（否则继承旧链路）。
- `extract` 依次询问所有 `TraceParser`，首个返回非 null 即采用；解析器内部异常被隔离，不影响后续。
- SkyWalking 的 `TID/SID` 正则必须带「前置非标识符字符」断言，否则 `segmentId=`、`traceId=` 这类键名会被误命中（已修，测试锁定）。
- `ThreadTraceHook` 契约在 `utils-support-common-starter` 的 `concurrent.threadflow` 包（门面侧），实现放在本模块，避免 common 反向依赖追踪模块。
- 测试只建一个门户类 `TraceFlowPortalTest`（挂在 `TraceFlow` 上），不单独测解析器/转化器实现类。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
