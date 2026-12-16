# utils-support-trace-starter — 链路追踪门户

**链路标识的唯一入口**：全局唯一 `traceId`、线程上下文、跨进程传递、数据来源/解析器/转化器 SPI。业务与框架只依赖本模块，不依赖任何 APM SDK。

## 快速开始

```java
// 1. 开启一条链路（32 位小写十六进制 traceId + 16 位 spanId）
TraceContext root = TraceFlow.start();

// 2. 绑定当前线程（同时写入所有可写来源，如 MDC）
TraceFlow.attach(root);

// 3. 派生节点 + 作用域执行（结束自动还原，池化线程安全）
TraceContext child = TraceFlow.child(root);
TraceFlow.run(child, () -> handle());

// 4. 跨进程传递（W3C traceparent）
Map<String, String> headers = new LinkedHashMap<>();
TraceFlow.inject(headers);                       // 00-<traceId>-<spanId>-01
TraceContext upstream = TraceFlow.extract(headers);

TraceFlow.detach();
```

## 能力

| 能力 | 入口 |
|---|---|
| 生成/派生 | `start()` / `start(traceId)` / `start(traceId, spanId)` / `child(parent)` |
| 读取 | `current()` / `traceId()` / `spanId()`（先看本地绑定，再看可用来源） |
| 绑定 | `attach` / `detach` / `run` / `supply` / `wrap(Runnable|Callable)` |
| 传递 | `injectHeader()` / `inject(Map)` / `extract(String)` / `extract(Map)` |
| 发现 | `sources()` / `source()` / `fromSource(name)` / `parser(name)` / `converter(name)` / `generator(name)` |

## SPI（按名注册，`META-INF/extensions`）

| 接口 | 本模块内置 | 由谁补充 |
|---|---|---|
| `TraceSource` | `flow` / `local`（`TraceFlowSource`） | `trace-mdc`（`mdc`）、`trace-arthas`（`arthas`）、`trace-skywalking`（`skywalking`）、`trace-opentelemetry`（`opentelemetry`/`otel`/`opnl`） |
| `TraceParser` | `w3c`/`traceparent`、`key-value`/`kv`、`skywalking`/`sw` | 自定义载体（如公司内部头） |
| `TraceConverter` | `hex`/`default`、`base64`/`sw` | 特殊线上表示 |
| `TraceIdGenerator` | `default`（`DefaultTraceIdGenerator`） | 与既有 ID 规则对齐时 |
| `ThreadTraceHook`（消费） | `trace`（`ThreadTraceHookBridge`） | 供 `ThreadFlow` 透传链路，无需用户装配 |

## 线程链路透传

`ThreadFlow` 的每个任务在**提交线程**捕获链路、执行线程绑定并在结束后解除：

```java
ThreadFlow.of("worker").addCallable(TraceFlow::traceId).executeSync(); // 继承提交线程 traceId
ThreadFlow.of("worker").trace(false).addCallable(TraceFlow::traceId);   // 显式关闭
```

未引入本模块时 `ThreadTraceHook` 查不到实现，门面任务行为与之前完全一致。

## 边界

- 只做「标识」：不采集日志、不落库、不导出 APM 数据。
- 纯 Java，只依赖 `utils-support-common-starter` 与 `slf4j-api`；Spring 配置绑定在 `spring-support-logger-*`。
