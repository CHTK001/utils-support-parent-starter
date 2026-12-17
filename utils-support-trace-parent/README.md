# utils-support-trace-parent — 链路追踪门户父模块

统一「链路追踪」能力的落点：**门户与契约**在 `utils-support-trace-starter`，**数据来源**各成一个 `trace-xx-starter`。上层（logger、runtime、业务）只依赖门户，不直接依赖任何 APM SDK。

| 模块 | 作用 | 依赖 |
|---|---|---|
| `utils-support-trace-starter` | 门户：`TraceFlow` / `TraceContext` / `TraceContextHolder` / `TraceIdGenerator`；SPI：`TraceSource` / `TraceParser` / `TraceConverter`；`ThreadTraceHook` 实现（线程链路透传） | `utils-support-common-starter` |
| `utils-support-trace-query-starter` | 查询：`TraceQuery` SPI（默认内存环形缓冲）+ `TraceQueries` 门面（埋点、按 traceId 看链路、按时间看最近记录） | 门户 |
| `utils-support-trace-mdc-starter` | 数据来源 `mdc`：读写 SLF4J MDC（`traceId` / `spanId` / `segmentId`） | 门户 + `slf4j-api` |
| `utils-support-trace-arthas-starter` | 数据来源 `arthas`：反射读 Arthas 上下文，缺失时回退 MDC / 系统属性 | 门户 + `slf4j-api` |
| `utils-support-trace-skywalking-starter` | 数据来源 `skywalking`：反射读 `TraceContext.traceId/segmentId/spanId` | 门户 |
| `utils-support-trace-opentelemetry-starter` | 数据来源 `opentelemetry`（别名 `otel` / `opnl`）：读 `Span.current().getSpanContext()`（OTel API 为 provided，由宿主 APM 提供） | 门户 + `opentelemetry-api`(provided) |

## 最小用法

```java
TraceContext ctx = TraceFlow.start();              // 全局唯一 traceId（32 hex）
TraceFlow.attach(ctx);                             // 绑定当前线程并同步到各来源（MDC…）
String traceparent = TraceFlow.injectHeader();     // W3C 跨进程传递
try {
    TraceFlow.run(TraceFlow.child(ctx), () -> handle());
} finally {
    TraceFlow.detach();
}
```

## 边界

- 本父模块只承载「链路标识的生成/传递/读写」；**日志写入、采集与存储**仍是 `spring-support-logger-starter` 的业务，APM 导出仍是 `utils-support-opentelemetry-starter` / `utils-support-skywalking-starter` 的能力。
- 纯 Java（除 `slf4j-api` 与宿主提供的 APM SDK 外零 Spring 依赖），Spring 绑定放在 `spring-*-logger-*` 装配模块。
- `utils-support-skywalking-starter` / `utils-support-opentelemetry-starter` 保留各自的 OAP 查询与 OTLP 导出能力；它们的**链路上下文读取**已下沉到本父模块的 `trace-*` 模块，不再各自实现一份。
