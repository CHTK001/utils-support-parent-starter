模块：utils-support-trace-query-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-trace-parent/utils-support-trace-query-starter｜构建：pom.xml｜最后更新：2026-12-17

# utils-support-trace-query-starter

## 1. 模块说明

- 定位：链路**查询**门户——记录 span，并提供「按 traceId 看链路」与「按时间看最近记录」两种读法。
- 依赖方向：本模块 → `utils-support-trace-starter`（上下文与标识的唯一来源）；不依赖任何存储/日志/APM 制品。
- 边界：只做记录与查询；采集、上报、持久化由具体 `TraceQuery` 实现或上层宿主决定。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.trace.query.TraceQuery`；门面 `TraceQueries`。
- 协作契约：`TraceQuery`（SPI）、`TraceSpan`（不可变记录）、`TraceFlow`（标识与上下文）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
|---|---|---|
| 埋点自动开/接续链路并记录起止 | 支持 | `TraceQueries.span(name, Supplier/Runnable)`；`TraceQueryPortalTest` 嵌套/异常/还原 5 例 |
| 异常标记 | 支持 | 异常路径记录 `error=true` 后原样抛出；测试 `failedSpanIsMarkedAndContextRestored` |
| 按 traceId 看链路 | 支持 | `spans(traceId)` 按开始时刻升序、同起点按结束降序（父在子前）；测试断言顺序与 `parentSpanId` |
| 按时间看最近记录 / 最近链路 | 支持 | `recent(limit)` / `traceIds(limit)`，降序 + limit 生效（`limit<1` 视为 1） |
| 检索（traceId/来源/名称/异常/耗时/时间窗） | 支持 | `search(TraceQueryFilter)` 默认实现基于 `recent` 过滤；测试 `searchFiltersByTraceServiceNameAndError` |
| 服务链路图谱（本地来源→目标） | 支持 | `topology(limit)` → `TraceEdge`；测试断言 3 次调用/1 次异常/错误率与排序 |
| 埋点元数据（pid/线程/类名/方法名/下游目标） | 支持 | `TraceQueries.decorate` + `TraceSpan.className()/methodName()/pid()/thread()/peer()`；测试 `recordedSpansCarryClassMethodPidThreadAndPeer` |
| 有界缓冲（默认 1 万条 / 单链路 2000 节点） | 支持 | `MemoryTraceQuery` 淘汰策略 |
| 持久化 / 跨进程查询 | 不支持 | 设计排除：默认实现只在进程内；需要时注册自定义 `TraceQuery` |
| 采样与聚合（按链路汇总耗时/错误率） | 未实测 | `TraceSpan` 已带起止与 error，聚合查询未提供 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
|---|---|---|---|---|---|
| `com.chua.common.support.trace.query.TraceQuery` | memory / default | `MemoryTraceQuery` | 本模块 | 支持 | 索引登记；`TraceQueries.query().name()=="memory"` 且实现只解析一次（测试锁定） |

## 4. 任务：已完成

- ~~新增查询模块：`TraceQuery` SPI + 内存实现 + `TraceQueries` 门面（埋点/链路查看/最近记录/清空）~~（2026-12-17，证据：`TraceQueryPortalTest` 5 run / 0 fail / 0 error / 0 skipped；`mvn -o test -f utils-support-trace-query-starter` BUILD SUCCESS）
- ~~服务链路图谱 + 检索 + 埋点元数据（`TraceEdge`、`topology(limit)`、`TraceQueryFilter`/`search`、自动记录 pid/线程/类名/方法名/peer）~~（2026-12-17，证据：`TraceQueryPortalTest` 9 run / 0 fail / 0 error / 0 skipped，`@Test` 9 = Tests run 9）
- ~~注册到 `utils-support-trace-parent` 与 utils 根 `dependencyManagement`~~（2026-12-17，证据：`mvn -o -q install -f utils-support-trace-parent` EXIT=0，7 个模块全绿）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 链路聚合视图（按 traceId 汇总总耗时/错误节点/节点数）未提供；需要时在 `TraceQuery` 增加派生查询或在门面做纯计算。
- 与 `spring-support-logger-starter` 的 `/v2/logger/traces` 未接线：那一侧查的是 KV 存储，本模块是独立内存缓冲；两者是否合并由宿主决定。

## 7. 上下文说明（大任务后必更新）

- 同一毫秒开始的嵌套 span 排序：`spans()` 用「开始升序 + 结束降序」，保证父在子前（`2026-12-17` 实测按开始时刻单键排序会把内层排在前面，测试先红后修）。
- `TraceQueries.query()` 解析一次并缓存（**不能每次新建**，否则写入与读取落在不同实例，记录全丢）；动态装配/测试用 `TraceQueries.reset()`。
- 只测门户：全部断言经 `TraceQueries` / `TraceFlow`，不直接测 `MemoryTraceQuery` 的方法。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
