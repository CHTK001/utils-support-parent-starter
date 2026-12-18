模块：utils-support-trace-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent｜构建：pom.xml｜最后更新：2026-12-16

# utils-support-trace-parent

## 1. 模块说明

- 定位：链路追踪能力的**聚合父模块**，自身不产出代码，只登记子模块与版本。
- 依赖方向：上层（`spring-support-*`、`spring-api-support-*`）→ 门户 `utils-support-trace-starter` → `utils-support-common-starter`；数据来源模块只依赖门户。
- 边界：只负责「链路标识的生成、传递、读写」；日志采集/存储归 `spring-support-logger-starter`，APM 导出归 `utils-support-opentelemetry-starter` / `utils-support-skywalking-starter`。
- 装配入口：无自动配置（纯 Java）；SPI 索引由各子模块 `META-INF/extensions` 提供。
- 协作契约：`TraceFlow` / `TraceContext` / `TraceSource` / `TraceParser` / `TraceConverter` / `TraceIdGenerator`（门户），`ThreadTraceHook`（门面侧透传钩子，实现在门户）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| 子模块登记与版本单源（门户 + 4 个数据来源） | 支持 | `pom.xml` 的 `<modules>` 与 `<dependencyManagement>` |
| 聚合构建（`mvn -o compile -f utils-support-trace-parent/pom.xml`） | 支持 | 2026-12-16 实测 EXIT=0；6 个模块全部 SUCCESS |
| 门户能力（traceId/绑定/传递/解析/转化） | 支持 | `utils-support-trace-starter` 的 `TraceFlow` 与 `TraceFlowPortalTest`（9/9） |
| 线程链路透传 | 支持 | 门户 `ThreadTraceHookBridge` + common 的 `ThreadFlow`（`TraceFlowPortalTest` 断言任务继承 traceId、`trace(false)` 关闭） |
| Spring 装配与配置绑定 | 不支持 | 设计排除：订阅方在 `spring-support-logger-*` 做 Bean 装配，本层保持纯 Java |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `com.chua.common.support.trace.TraceSource` | flow / local | `TraceFlowSource` | utils-support-trace-starter | 支持 | `META-INF/extensions/com.chua.common.support.trace.TraceSource` |
| `com.chua.common.support.trace.TraceSource` | mdc | `MdcTraceSource` | utils-support-trace-mdc-starter | 支持 | 同接口索引（多 jar 合并） |
| `com.chua.common.support.trace.TraceSource` | arthas | `ArthasTraceSource` | utils-support-trace-arthas-starter | 支持（消费方接入已验证） | 索引登记齐；2026-12-17 `spring-support-logger-arthas-starter` 已接入：诊断期间写 `arthas.traceId/arthas.spanId` 系统属性，`available()` 的 Arthas 核心类探测仍按宿主是否 attach 决定；本机无 Arthas 真实上下文，读取路径未实测 |
| `com.chua.common.support.trace.TraceSource` | skywalking | `SkywalkingTraceSource` | utils-support-trace-skywalking-starter | 未实测 | 索引登记齐；需宿主挂 SkyWalking Agent 才有活动上下文 |
| `com.chua.common.support.trace.TraceSource` | opentelemetry / otel / opnl | `OtelTraceSource` | utils-support-trace-opentelemetry-starter | 未实测 | 索引登记齐；需业务线程 Span 处于 current 状态 |
| `com.chua.common.support.trace.TraceParser` | w3c / key-value / skywalking | `W3cTraceParser` / `KeyValueTraceParser` / `SkywalkingTraceParser` | utils-support-trace-starter | 支持 | `TraceFlowPortalTest` 三种载体解析 + 无关文本返回 null |
| `com.chua.common.support.trace.TraceConverter` | hex / base64 | `HexTraceConverter` / `Base64TraceConverter` | utils-support-trace-starter | 支持 | `TraceFlowPortalTest` 归一与往返；未注册名回落恒等 |
| `com.chua.common.support.trace.TraceIdGenerator` | default | `DefaultTraceIdGenerator` | utils-support-trace-starter | 支持 | `TraceFlowPortalTest` 32 hex 唯一性 |
| `com.chua.common.support.concurrent.threadflow.ThreadTraceHook`（消费） | trace | `ThreadTraceHookBridge` | utils-support-trace-starter | 支持 | 索引登记；`ThreadFlow` 经 `ServiceProvider` 取用，跨线程继承 traceId 已断言 |
| `com.chua.common.support.trace.query.TraceQuery` | memory / default | `MemoryTraceQuery` | utils-support-trace-query-starter | 支持 | 索引登记 + `TraceQueryPortalTest` 5/5（链路顺序、最近记录、limit、清空、单实例） |
| `com.chua.runtime.spy.RuntimeTrace`（消费，非 SPI） | — | 运行时薄别名 | utils-support-runtime-spy | 支持 | 只委托 `TraceFlow`（scope/call/run/traceparent）；`RuntimeSpy.capture()` 插桩栈为空时回落门户 traceId |

## 4. 任务：已完成

- ~~新建 `utils-support-trace-parent` 与门户 `utils-support-trace-starter`（`TraceFlow` / `TraceContext` / `TraceContextHolder` / `TraceIdGenerator` / `DefaultTraceIdGenerator`，W3C 跨进程传递、KV 头解析）~~（2026-12-16，证据：`mvn -o -q compile -f utils-support-trace-parent/pom.xml` EXIT=0；`TraceFlowPortalTest` 9 run / 0 fail / 0 error / 0 skipped）
- ~~新建 4 个数据来源模块 `trace-mdc` / `trace-arthas` / `trace-skywalking` / `trace-opentelemetry`（各带 SPI 索引）~~（2026-12-16，证据：聚合编译 SUCCESS；`TraceFlow.sources()` 含 `flow`）
- ~~`TraceContextProvider` / `TraceContextSnapshot` 从 common-starter 下沉到门户（消除跨模块 split package），旧 middleware 实现与索引删除~~（2026-12-16，证据：common 与 middleware 两模块 `mvn -o -q compile` EXIT=0）
- ~~修 `SkywalkingTraceParser` 误把 `segmentId=` 当 `TID=` 解析（正则加标识符前置断言）~~（2026-12-16，证据：`TraceFlowPortalTest` 从 8/9 转 9/9）
- ~~补齐 OpenTelemetry 来源的门户测试（旧 `OtelTraceContextProviderTest` 随实现删除），并把实现从反射改为直接调用 OTel API（provided）~~（2026-12-16，证据：`OtelTraceSourcePortalTest` 3/3 真实 API 注入）
- ~~跨平台验收：`TraceProbe`（27 断言）本机 Windows + 192.168.200.200 Docker（Temurin 25 / Ubuntu 26.04 / x86_64）各 27/27 PASS~~（2026-12-16，证据：`temp/trace-probe/linux-out.txt`、`linux-env.txt`；容器与镜像验后已删）
- ~~消费方接入：`spring-support-logger-arthas-starter` 接入本门户——`traceId` 改由 `TraceFlow` 生成/派生、父链路读 `TraceFlow.current()`（缺失回落 MDC）、诊断期间把标识写进 `arthas.traceId/arthas.spanId` 供 `ArthasTraceSource` 读取~~（2026-12-17，证据：该模块 pom 增加 `utils-support-trace-starter` + `utils-support-trace-arthas-starter`；`mvn -o -q -pl spring-support-logger-arthas-starter compile` EXIT=0；`LoggerArthasBridgeTest` 5 run / 0 fail / 0 error / 0 skipped；在消费方运行时 classpath 上跑 `temp/trace-portal-wiring/TracePortalWiringProbe`：`fromSource("arthas")` 命中 `ArthasTraceSource`、`TraceFlow.start()` 产出 32 位 hex、自带 `newTraceId()` 已不存在；`available()=false` 属正确读数——本机未 attach 时 Arthas 核心类不在 classpath）
- ~~消费方接入（运行时侧）：`utils-support-runtime-protocol` 的 `SkyWalkingPropagator` 接入本门户——`traceId/spanId/segmentId` 改取 `TraceFlow` 上下文，删除自带 UUID 生成器~~（2026-12-17，证据：该模块 pom 增加 `utils-support-trace-starter`；`mvn -o -q -pl utils-support-runtime-parent/utils-support-runtime-protocol compile` 与 `mvn -o -q compile -f utils-support-runtime-parent/pom.xml` 均 EXIT=0；探针 `temp/trace-portal-wiring/RuntimeProtocolTraceProbe`：attach 后 sw8 往返 `TRACE_ID_MATCH=true`/`SPAN_ID_MATCH=true`，无上下文时仍产出 32/16 位 ID，`generateTraceId`/`generateSpanId` 已删除）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- Arthas / SkyWalking / OpenTelemetry 三个来源的**真实链路**未实测：需要宿主挂对应 Agent 或 SDK（本机不具备），文档已如实标注「未实测」，不得据静态反射路径声称支持。
- `spring-support-*` 侧的 `TraceContextProvider` 兼容读取已切到门户，但 middleware 模块 `README` / `docs/MODULE.md` 里仍有过期的 `TraceContextProvider` 行，待随下次文档同步清理。

## 7. 上下文说明（大任务后必更新）

- 门面入口只有 `TraceFlow`（静态门面）；业务不得 `new` 任何实现，`TraceSource` / `TraceParser` / `TraceConverter` / `TraceIdGenerator` 一律经 SPI 按名取用。
- 包名统一 `com.chua.common.support.trace`（门户），数据来源在 `.trace.mdc` / `.trace.arthas` / `.trace.skywalking` / `.trace.otel` 子包。
- `attach(ctx)` = 绑当前线程 + 对**每个**可写来源 `inject`（含 MDC）；`detach()` = 清线程 + 清各来源。`run` / `supply` / `wrap` 是「用完自动还原」，池化线程必须用它或成对的 attach/detach。
- `ThreadFlow` 的追踪透传：`AbstractThreadExecutor.addTask/addCallable` 在**提交线程**捕获、执行线程 `restore` 后 `detach`；`ThreadFlow.trace(false)` 可关闭；未装配本模块时门面行为完全不变。
- `TraceContextSnapshot`（只读三元组）保留在门户；`TraceContext.snapshot()` 是它与门户上下文的桥。
- 易踩坑：SkyWalking 的 `TID/SID` 提取必须带「前置非标识符字符」断言，否则 `segmentId=xxx` 会被误命中（已修，`TraceFlowPortalTest` 锁定）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
