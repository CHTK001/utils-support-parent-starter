# utils-support-trace-query-starter — 链路查询

给「链路追踪」与「普通查看」两种读法提供统一入口：埋点记录 span，按 `traceId` 看整条链路，或按时间看最近记录。

## 快速开始

```java
// 埋点：自动开/接续链路，记录起止与异常，退出还原上一层
String orderId = TraceQueries.span("OrderService#submit", () -> submit());

// 链路追踪：按 traceId 看整条链路（按开始时刻升序，父在子前）
List<TraceSpan> chain = TraceQueries.spans(traceId);
chain.forEach(s -> log.info("{} {}ms error={}", s.name(), s.costMillis(), s.error()));

// 普通查看：最近记录 / 最近链路
TraceQueries.recent(20).forEach(s -> log.info("{} {} {}", s.traceId(), s.name(), s.costMillis()));
List<String> latest = TraceQueries.traceIds(10);

// 治理
TraceQueries.clear();
```

## 能力

| 能力 | 入口 |
|---|---|
| 埋点（有返回值 / 无返回值） | `TraceQueries.span(name, Supplier)` / `span(name, Runnable)` |
| 直接记录一条已构造的 span | `TraceQueries.record(TraceSpan)` |
| 按链路查看 | `TraceQueries.spans(traceId)` |
| 检索 | `TraceQueries.search(TraceQueryFilter)`（traceId / 来源 service / 名称包含 / 仅异常 / 最小耗时 / 时间窗 / limit） |
| 服务链路图谱 | `TraceQueries.topology(limit)` → `TraceEdge(from,to,calls,errors,avgCostMillis,lastSeen)` |
| 埋点自带元数据 | 每条记录自动带 `pid` / `thread` / `class` / `method`（调用方帧）与可选 `peer`（下游目标） |
| 按时间查看 | `TraceQueries.recent(limit)` / `traceIds(limit)` |
| 清空 | `TraceQueries.clear()` |
| 换实现 | SPI `TraceQuery`（默认 `memory`），`TraceQueries.reset()` 重新解析 |

## 默认实现（`memory`）

进程内 `LinkedHashMap` 有界缓冲：默认 **10000** 条，单链路最多 **2000** 个节点（超出淘汰该链路最早的）。写路径 O(1) 尾部追加 + 同 `spanId` 覆盖（结束覆盖开始）；读路径加锁返回不可变快照。**不持久化**，进程重启即丢；需要留存或跨进程查询时注册自己的 `TraceQuery`（如写日志 KV 或 APM 后端）。

## 边界

- 只做「记录 + 查询」，不做采集代理、不上报远端；标识仍由 `utils-support-trace-starter` 的门户生成。
- 写失败静默（`TraceQueries.record` 内部 catch），绝不影响业务；查询不可用时返回空列表而不是抛异常。
