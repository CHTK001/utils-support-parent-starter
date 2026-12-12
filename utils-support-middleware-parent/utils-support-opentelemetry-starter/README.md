# utils-support-opentelemetry-starter

> OpenTelemetry **可观测性中间件集成模块**：封装 OpenTelemetry Java SDK 的生命周期，默认用内存导出器缓存 Span 并提供本地链路查询；内置 **OTLP/HTTP JSON 外发**；同时以 SPI 方式接入 `Engine`（数据源引擎）与 `OtnlEngine`（APM 查询）两套体系，并提供 Spring Boot 自动装配。
>
> 版本：`4.0.0.51`｜JDK：`25`（`maven.compiler.source/target=25`）｜包名：`com.chua.opentelemetry.support`（`client` / `config` / `datasource` / `engine` / `otlp` 五个包）

---

## 目录

- [1. 模块定位](#1-模块定位)
- [2. 核心 API 与速查表](#2-核心-api-与速查表)
- [3. 快速开始](#3-快速开始)
- [4. 配置项](#4-配置项)
- [5. SPI 扩展点与自动装配](#5-spi-扩展点与自动装配)
- [6. 构建与依赖](#6-构建与依赖)
- [7. 边界：这些能力不在本模块](#7-边界这些能力不在本模块)

---

## 1. 模块定位

### 1.1 Maven 坐标

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-opentelemetry-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

模块位置：`utils-support-parent-starter/utils-support-middleware-parent/utils-support-opentelemetry-starter`。
POM 描述：*「OpenTelemetry 可观测性中间件集成模块，提供 Engine 引擎与 OpenTelemetryClient（纯 Java，不含 Spring）」*。核心类自 `4.0.0.50` 引入；OTLP 外发与旧版兼容连接器自 `4.0.0.51` 引入。Spring 绑定在 parent 层的 `spring-support-logger-opentelemetry-starter`（配置前缀 `plugin.logger.opentelemetry.*`，装配类 `LoggerOpenTelemetryAutoConfiguration`），本模块**不声明任何 Spring 依赖**（`规则.md` §8.1）。

### 1.2 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| SDK 封装 | `OpenTelemetrySdk` / `SdkTracerProvider` 的生命周期封装；未指定导出器时用 `InMemorySpanExporter` 把 Span 缓存到进程内存 | 不是 APM 后端，也没有官方 OTLP exporter 依赖；OTLP 外发由模块内的 `OtlpSpanExporter` 自己实现 |
| OTLP 外发 | `otlp/*`：把 `SpanData` 序列化为 OTLP/HTTP **JSON** 后 POST 到 `<endpoint>/v1/traces`；日志经 `OtlpLogBridge` + `OtlpLogExporter` POST 到 `<endpoint>/v1/logs`；支持附加头与 Basic 认证 | **不支持 gRPC 与 protobuf**；不支持指标信号外发（日志外发走 `/v1/logs`） |
| 查询模型 | 把 SDK `SpanData` 转成 `utils-support-runtime-protocol` 的 `Span` / `Trace` / `SpanEvent` / `StatusCode`，提供 `traces()` / `spans()` 等轻量查询入口 | 不提供指标时序、拓扑、告警、日志的存储与查询（OtnlEngine 侧明确返回空/不支持） |
| 接入方式 | `OpenTelemetryClient.builder()` 裸用；`Engine.create("opentelemetry")` / `ServiceProvider.of(OtnlEngine.class).getExtension("opentelemetry")` SPI 装配；Spring Boot 自动装配见 parent 层的 `spring-support-logger-opentelemetry-starter` | 不提供 Java Agent / 字节码增强自动埋点，Span 需通过 `startSpan()` / `scopeSpan(...)` / `tracer()` 自行创建并挂载作用域 |
| 引擎能力 | `OpenTelemetryEngine` 实现只读数据源引擎；`OpenTelemetryOtnlEngine` 提供服务/实例/端点/链路四类 APM 查询 | 不支持 SQL 执行、元数据、Lambda 增删改与数据写入（相关方法一律抛 `UnsupportedOperationException` 或返回 null） |

### 1.3 常用能力速查

| 需求 | 入口 | 说明 |
| --- | --- | --- |
| 创建客户端 | `OpenTelemetryClient.builder()` | `serviceName` / `endpoint` / `sampler` / `spanExporter` / `spanLimits` / `resource` / `attributes` 链式配置 |
| 快速建 Span | `client.startSpan(name)`、`startSpan(name, SpanKind)` | 复杂场景用 `client.tracer()` 拿原生 `Tracer` |
| 查链路 | `client.traces()` / `client.trace(traceId)` | 内存 Span 按 traceId 聚合成 `Trace`（含根 Span、起止时间） |
| 查 Span | `client.spans()` / `client.spans(name)` / `client.spansByTraceId(traceId)` | 返回协议模型 `Span` 列表 |
| 采样策略 | `OpenTelemetrySampler.of(name, ratio)` | `always_on` / `always_off` / `parent_based` / `trace_id_ratio`，非法名直接抛异常 |
| 当数据源引擎 | `OpenTelemetryEngine`（`@Spi("opentelemetry")`） | 多数据源管理 + `traces()` / `spans()` 委托，只读 |
| APM 查询 | `OpenTelemetryOtnlEngine`（`@Spi("opentelemetry")`） | `services` / `instances` / `endpoints` / `traces` / `trace` / `health` |
| Spring Boot 接入 | 由 `spring-support-logger-opentelemetry-starter` 提供：`plugin.logger.opentelemetry.*` 配置 + `LoggerOpenTelemetryAutoConfiguration`（注册客户端 Bean 并登记到 `OpenTelemetryClientHolder`） | 本模块保持纯 Java，单独引入不会注册任何 Bean |
| 链路上下文 | `OtelTraceContextProvider`（SPI `opentelemetry`） | 读当前线程活动 Span 的 `traceId`/`spanId`（无 segment 概念），供 `spring-support-logger-starter` 写 MDC |

---

## 2. 核心 API 与速查表

### 2.1 OpenTelemetryClient —— SDK 生命周期 + 本地查询

`com.chua.opentelemetry.support.client.OpenTelemetryClient`，实现 `AutoCloseable`。

**构建**：`OpenTelemetryClient.builder()` 返回 `OpenTelemetryClientBuilder`：

| 构建方法 | 说明 |
| --- | --- |
| `serviceName(String)` | 服务名，同时作为内部 Tracer 的标识，默认 `unknown-service` |
| `endpoint(String)` | OTLP 接收机地址（仅记录；日志桥据此派生裸端点 setting，本地查询模式下不生效） |
| `setting(OtlpSetting)` | 完整 OTLP 设置（端点/认证/压缩/连接器齐全）；优先于 `endpoint(...)`，Span 与日志共用同一份 |
| `sampler(Sampler)` | 采样器，默认 `Sampler.alwaysOn()` |
| `spanExporter(SpanExporter)` | 指定后进入「传输模式」（`SimpleSpanProcessor` 转发）；不指定则用 `InMemorySpanExporter`（「本地查询模式」） |
| `spanProcessor(SpanProcessor)` | 已组装的处理器（如 OTLP 的 `BatchSpanProcessor`），优先于 `spanExporter(...)`；进入传输模式 |
| `resource(Resource)` / `attributes(Attributes)` / `attribute(String, String)` | 资源与属性；设置过 attributes 时会合并进 Resource |
| `spanLimits(SpanLimits)` | Span 限制，默认 `SpanLimits.getDefault()` |
| `build()` | 构建客户端 |

**创建 Span**：`startSpan(String name)`、`startSpan(String name, SpanKind kind)` 只建 Span 不挂作用域；`scopeSpan(name, kind, parentCtx)` 建 Span 并自动 `makeCurrent()` 返回 `Scope`（`try-with-resources` 关作用域、不结束 Span，Span 仍需调用方 `end()`），未传父上下文时以当前线程上下文为父；`startScopedSpan(name, kind, parentCtx)` 只建 Span 不挂作用域，需业务方自己 `makeCurrent()`；复杂用法通过 `tracer()` 获取 `io.opentelemetry.api.trace.Tracer`。

**查询**（本地查询模式下从内存导出器读取，查询前会 `forceFlush`，最多等 5 秒）：

| 方法 | 返回 | 说明 |
| --- | --- | --- |
| `traces()` | `List<Trace>` | 全部 Trace，按 traceId 分组拼装，含根 Span 与起止时间 |
| `trace(String traceId)` | `Trace` | 指定 Trace，无则 null |
| `spans()` | `List<Span>` | 全部 Span |
| `spans(String name)` | `List<Span>` | 按 Span 名称过滤 |
| `spansByTraceId(String traceId)` | `List<Span>` | 指定 Trace 的 Span |
| `isClosed()` | `boolean` | 是否已关闭 |

**属性映射**：Span 属性 `class` / `method` / `descriptor` / `message` / `error.type` / `error.message` 分别写入协议模型的 `className` / `methodName` / `descriptor` / `message` / `errorType` / `errorMessage`；其余属性不参与协议模型。状态码 `OK` / `ERROR` / 其余分别映射为 `StatusCode.OK` / `StatusCode.ERROR` / `StatusCode.UNSET`。

**关闭语义**：`close()` 幂等（`AtomicBoolean` 保证），依次关闭 `SdkTracerProvider` 与内存导出器（各等 5 秒）。**关闭后** `startSpan(...)` / `tracer()` / `tracerProvider()` 抛 `IllegalStateException`；查询方法返回空列表，`trace(traceId)` 返回 null。

**访问器**：`getServiceName()` / `getEndpoint()` / `getOtlpSetting()`（完整设置，未传 `setting(...)` 时为 null）/ `getOpenTelemetry()` / `tracerProvider()` / `isClosed()`。

### 2.2 OpenTelemetryEngine —— Engine SPI 引擎

`com.chua.opentelemetry.support.engine.OpenTelemetryEngine`，`@Spi("opentelemetry")`，实现 `com.chua.common.support.lang.datasource.engine.Engine`；也可直接 `new` 后手动装数据源（自动装配就是这么做的）。

| 方法 | 说明 |
| --- | --- |
| `addDataSource(String name, OpenTelemetryClient client)` | 登记客户端；同名替换时关闭旧数据源；首个登记的成为默认数据源 |
| `addDataSource(String name, String baseUrl)` | 传地址字符串，内部以该名称作为服务名创建客户端 |
| `addDataSource(String name, EngineDataSource<?> ds)` | 底层源仅接受 `OpenTelemetryClient` 或 URL 字符串，其它类型抛 `IllegalArgumentException` |
| `client()` / `client(String name)` | 取默认/指定数据源的客户端；未注册任何数据源、名字不存在或数据源已关闭时抛异常（`name` 为 null 返回 null） |
| `traces()` / `trace(traceId)` / `spans()` / `spans(name)` / `spansByTraceId(traceId)` | 委托给默认数据源的客户端 |
| `dataSourceNames()` | 已注册数据源名称快照 |
| `setDefaultDataSourceName(String)` / `getDefaultDataSourceName()` | 默认数据源 |
| `getDataSource()` / `getDataSource(String)` | 取数据源封装，未注册返回 null（由调用方判空） |
| `close()` / `isClosed()` | 关闭全部数据源（幂等，单个失败不影响其余）；关闭后禁止再变更或获取数据源 |

**只读边界**（实现 `Engine` 接口的其余方法）：`store(...)`、`execute(...)`、`query(Class)`、`update(Class)`、`delete(Class)`、`meta()` 一律抛 `UnsupportedOperationException`；`supportsMeta()` 恒为 `false`；`getExecutor(...)`（已 `@Deprecated`）与 `getDialect(...)` 恒为 null。

### 2.3 OpenTelemetryOtnlEngine —— APM 查询 SPI

`com.chua.opentelemetry.support.engine.OpenTelemetryOtnlEngine`，`@Spi("opentelemetry")`，实现 `com.chua.common.support.apm.OtnlEngine`。Span 数据来自 `OpenTelemetryClientHolder` 中登记的客户端；**一个客户端就是一个服务**。

| 方法 | 行为 |
| --- | --- |
| `name()` | 返回 `"opentelemetry"` |
| `capabilities()` | 服务、实例、端点、链路、日志五项（`CAP_SERVICES` / `CAP_INSTANCES` / `CAP_ENDPOINTS` / `CAP_TRACES` / `CAP_LOGS`） |
| `status()` | 未装配客户端（`plugin.logger.opentelemetry.enabled=false` 或模块未引入）或已关闭 → `OtnlStatus.unavailable`；本地内存模式 → `available`（`in-memory` / `agent`）；外发模式 → `remote`（回显外发端点并提示去接收端按 traceId 查） |
| `services(OtnlQuery)` | 单个 `OtnlService`：按时间窗口聚合 Span 的调用数、avg/p95/p99、错误率，标签 `source=opentelemetry-sdk` |
| `instances(serviceName, query)` | 单个 `OtnlInstance`：平台 `JAVA`，附 `host` / `pid` 标签 |
| `endpoints(serviceName, query)` | 按 Span 名聚合的 `OtnlEndpoint` 列表，支持关键字过滤；Span 名为空时用 `class#method` |
| `traces(OtnlQuery)` | 链路摘要列表：时间窗口 / 服务 / 端点 / 仅错误（`OtnlTraceState.ERROR`）过滤；按耗时或开始时间降序，分页 |
| `trace(String traceId)` | 完整链路：`OtnlSpan` 列表（根 Span 标记 `Entry`，其余 `Local`），附 `class` / `method` / `error.type` 标签；错误 Span 生成 `event=error` 的日志 |
| `health(OtnlQuery)` | 无 Span → `OtnlHealth.empty`；错误率 > 1% → `DEGRADED`，否则 `HEALTHY` |
| `topology(query)` / `metrics(query)` | SDK 侧无此数据，返回 `OtnlTopology.empty()` / `OtnlMetricSeries.empty()` |
| `alarms(query)` | 返回空列表 |
| `logs(query)` | 经 `OtlpLogBridge` 本地查询（分页），未装配桥时返回空列表 |
| `close()` | 空实现（客户端由 Spring 容器管理） |

时间窗口：`OtnlQuery` 未提供时间时，默认取「当前时间往前 30 分钟」。

### 2.4 支撑组件

| 类 | 职责 |
| --- | --- |
| `client.OpenTelemetryClientHolder` | 进程级客户端登记处（`register` / `get` / `unregister`）。SPI 引擎是无参构造，拿不到 Spring Bean；由自动装配在创建客户端后登记，容器关闭时注销 |
| `config.OpenTelemetrySampler` | `of(String name, double ratio)` 把策略字符串转 `Sampler`：`always_on` / `always_off` / `parent_based` / `trace_id_ratio`（ratio 限 0.0~1.0，越界抛 `IllegalArgumentException`）；空名回落 `alwaysOn`，未识别名在装配时立即抛异常 |
| `datasource.OpenTelemetryDataSource` | `EngineDataSource<OpenTelemetryClient>` 封装：`name()` / `getSource()` / `setSource(Object)`（仅接受 `OpenTelemetryClient`）/ `url()`；`getDialect()` 恒 null、`setDialect(非null)` 抛异常；`username()` / `password()` 恒 null（凭据封装在客户端内）；`close()` 幂等 |

---

## 3. 快速开始

### 3.1 Spring Boot 自动装配

本模块是纯 Java 库，不注册任何 Bean。自动装配由 parent 层模块提供：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>spring-support-logger-opentelemetry-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

```yaml
plugin:
  logger:
    opentelemetry:
      enabled: true
      endpoint: http://127.0.0.1:4318   # 留空则只保留进程内存查询
```

它注册 `OpenTelemetryClient` Bean，把客户端登记到 `OpenTelemetryClientHolder`（供 SPI 引擎取用），并把同一份完整 `OtlpSetting` 透传给客户端（日志桥靠它拿认证/连接器/压缩）。HTTP 请求级 Span 由 `LoggerOpenTelemetryWebAutoConfiguration` 另行装配；`OpenTelemetryEngine` 由调用方按需登记数据源即可。完整键位见该模块 `LoggerOpenTelemetryProperties`（前缀 `plugin.logger.opentelemetry`）。

### 3.2 纯 SDK（无需 Spring 容器）

```java
import com.chua.opentelemetry.support.client.OpenTelemetryClient;
import com.chua.runtime.protocol.Span;
import com.chua.runtime.protocol.Trace;
import io.opentelemetry.api.trace.SpanKind;

try (OpenTelemetryClient client = OpenTelemetryClient.builder()
        .serviceName("demo-service")
        .build()) {                       // 未指定 spanExporter → InMemorySpanExporter

    client.startSpan("demo-request", SpanKind.INTERNAL).end();

    List<Span> spans = client.spans();
    List<Trace> traces = client.traces();
}                                         // close() 释放 SdkTracerProvider 与内存导出器
```

### 3.3 SPI / 引擎方式

```java
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.opentelemetry.support.client.OpenTelemetryClient;
import com.chua.opentelemetry.support.engine.OpenTelemetryEngine;
import com.chua.runtime.protocol.Trace;

// SPI 方式（META-INF/extensions 登记：opentelemetry=...OpenTelemetryEngine）
OpenTelemetryEngine engine = (OpenTelemetryEngine) Engine.create("opentelemetry");

// 或与自动装配等价的手动装配
OpenTelemetryClient client = OpenTelemetryClient.builder().serviceName("demo-service").build();
engine.addDataSource("default", client);

List<Trace> traces = engine.traces();
OpenTelemetryClient defaultClient = engine.client();

engine.close();
```

`OpenTelemetryOtnlEngine` 以同名 SPI（`opentelemetry`）注册在 `META-INF/extensions/com.chua.common.support.apm.OtnlEngine`，读取的是 `OpenTelemetryClientHolder` 里登记的同一个客户端；未装配客户端时 `status()` 明确报告不可用。

---

## 4. 配置项

本模块**没有任何配置项**：它是纯 Java 库，不解析 yaml、不注册 Bean。

OTLP 与 SDK 的配置前缀是 `plugin.logger.opentelemetry`，由 parent 层 `spring-support-logger-opentelemetry-starter` 的 `LoggerOpenTelemetryProperties`（`@ConfigurationProperties(prefix = "plugin.logger.opentelemetry")`）绑定：

| 键 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `plugin.logger.opentelemetry.enabled` | `boolean` | `true` | 是否装配客户端与引擎；`false` 时本模块零装配 |
| `plugin.logger.opentelemetry.service-name` | `String` | `unknown-service` | 服务名，用于 `InstrumentationScopeInfo` 标识 |
| `plugin.logger.opentelemetry.sampler` | `String` | `always_on` | 采样策略：`always_on` / `always_off` / `parent_based` / `trace_id_ratio` |
| `plugin.logger.opentelemetry.ratio` | `double` | `1.0` | 采样概率，仅 `trace_id_ratio` 有效，须在 0.0~1.0 |
| `plugin.logger.opentelemetry.endpoint` | `String` | 无（null） | OTLP/HTTP 基础地址或完整 traces 地址；留空只在进程内存保留 Span |
| `plugin.logger.opentelemetry.public-key` | `String` | 无 | Basic 认证用户名，可空 |
| `plugin.logger.opentelemetry.secret-key` | `String` | 无 | Basic 认证口令，可空 |
| `plugin.logger.opentelemetry.compression` | `String` | 空 | `gzip` 或空（不压缩） |
| `plugin.logger.opentelemetry.timeout-ms` | `long` | `10000` | 单次导出超时毫秒 |
| `plugin.logger.opentelemetry.connector` | `String` | `http` | 传输连接器：`http`（标准 OTLP/JSON）/ `skywalking-11.0` / `skywalking-10` |
| `plugin.logger.opentelemetry.instrument-http` | `boolean` | `true` | 是否为 HTTP 请求生成 server Span（Web 自动配置消费） |
| `plugin.logger.opentelemetry.ignore-paths` | `List<String>` | `[/actuator]` | 不埋点的路径前缀（Web 自动配置消费） |

> 键名说明：`service-name` 对应字段 `serviceName`，Spring Boot 宽松绑定下两种写法均可；其余键与字段同名。
> 旧的 `plugin.otlp.*` 前缀已不再读取（Spring 绑定已迁至 logger 模块），部署侧按 `plugin.logger.opentelemetry.*` 配置。

---

## 5. SPI 扩展点

本模块提供 4 个注册文件（`src/main/resources/META-INF/extensions/`，均不含 Spring）：

| 文件 | 注册内容 |
| --- | --- |
| `com.chua.common.support.lang.datasource.engine.Engine` | `opentelemetry=com.chua.opentelemetry.support.engine.OpenTelemetryEngine` |
| `com.chua.common.support.apm.OtnlEngine` | `opentelemetry=...OpenTelemetryOtnlEngine` |
| `com.chua.common.support.trace.TraceContextProvider` | `opentelemetry=...OtelTraceContextProvider` |
| `com.chua.common.support.network.server.transfer.TransferConnector` | `skywalking-11.0=...SkywalkingLegacyIdsConnector`、`skywalking-10=...SkywalkingZipkinConnector` |

SPI 注册文件格式为「名称=实现类全限定名」；实现类均标注 `@Spi(...)`。

扩展指引：

- **OTLP 外发**：自动装配在 `spring-support-logger-opentelemetry-starter` 里接好了 `plugin.logger.opentelemetry.*`，并把同一份完整 `OtlpSetting` 喂给 Span 处理器与客户端（日志桥据此拿认证/连接器）；需自定义目标时用门户 `OtlpExporters.processor(OtlpSetting)` 或 `OtlpExporters.exporter(OtlpSetting)`，不要自己拼报文。
- **接别的 APM 后端**：实现 `OtnlEngine` 契约（契约在 `utils-support-common-starter` 的 `com.chua.common.support.apm` 包），按「名称=实现类」格式登记到对应 extensions 文件即可；本模块的 `OpenTelemetryOtnlEngine` 可作参考实现。
- **链路上下文**：其它 APM 需要把 traceId 写进日志时，实现 `com.chua.common.support.trace.TraceContextProvider` 并登记；`spring-support-logger-starter` 会按 `skywalking` / `opentelemetry` 两个名称读取，不需要 logger 依赖具体 SDK。

---

## 6. 构建与依赖

```bash
mvn -o -q compile -DskipTests   # 在 utils-support-parent-starter 下
```

依赖清单（`pom.xml`）：

| 依赖 | Scope | 用途 |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile | 基础工具与 SPI 契约（`Engine` / `OtnlEngine` / `Wraps` / `StringUtils`） |
| `com.chua:utils-support-datasource-starter` | compile | 数据源 SPI：`Dialect` / `EngineDataSource` |
| `com.chua:utils-support-runtime-protocol` | compile（`${project.version}`） | 运行时协议模型：`Span` / `Trace` / `SpanEvent` / `StatusCode` |
| `io.opentelemetry:opentelemetry-sdk` | compile | OpenTelemetry SDK 聚合包（POM 注释标注 1.66.0，提供 `OpenTelemetrySdk`/Builder；实际版本由父工程统一管理） |
| `io.opentelemetry:opentelemetry-sdk-trace` | compile | `1.68.0`（与 `opentelemetry-sdk` 带入的 `sdk-common 1.68` 对齐；1.62 的 `SimpleSpanProcessor` 依赖已被删除的 `SemConvAttributes`，会运行期 `NoClassDefFoundError`） |
| `io.opentelemetry:opentelemetry-sdk-testing` | compile | `1.62.0`，`InMemorySpanExporter`（默认无 OTLP 传输时缓存 Span） |
| `com.fasterxml.jackson.core:jackson-databind` | compile | OTLP/HTTP JSON 报文序列化（与 SkyWalking 同口径只用 Jackson，不引入官方 exporter） |
| `org.projectlombok:lombok` | provided | `@Slf4j` |

版本口径：模块版本随父工程 `utils-support-middleware-parent`（当前 `4.0.0.51`）；`opentelemetry-sdk` 由根 POM 管理（1.66.0 聚合包，实际带入 `sdk-common 1.68`）；`opentelemetry-sdk-trace` 根 POM 已对齐到 **1.68.0**（与 sdk-common 同版本），`opentelemetry-sdk-testing` 为 `1.62.0`（仓库只有该版本，`InMemorySpanExporter` 与 1.68 兼容）。

**本模块不声明任何 Spring 依赖**；消费方若是 Spring 宿主，同时引入 `spring-support-logger-opentelemetry-starter` 获得 `plugin.logger.opentelemetry.*` 绑定与 Bean 装配。

测试：`src/test` 共 24 个用例（`OtlpExportersTest` 11 / `SkywalkingTransferConnectorsTest` 4 / `OtelTraceContextProviderTest` 2 / `OpenTelemetryClientPortalTest` 2 / `OpenTelemetryOtnlEngineStatusTest` 2 / `OtlpLogBridgePortalTest` 3），全部走本地真实 HTTP 桩或官方 API，不 mock 产品逻辑。跑法见 `utils-support-parent-starter/AGENTS.md`。

---

## 7. 边界：这些能力不在本模块

| 能力 | 现状 |
| --- | --- |
| OTLP / Collector 外发 | 内置 **OTLP/HTTP JSON** 外发（`otlp/*`）：traces 发 `/v1/traces`，日志发 `/v1/logs`；**不支持 gRPC 与 protobuf**，不发指标信号 |
| 指标时序 / 拓扑 / 告警（OpenTelemetry SDK 侧） | `OpenTelemetryOtnlEngine` 明确不支持：`metrics()` / `topology()` 返回 empty，`alarms()` 返回空列表（这些需要 Collector/后端）；`logs(query)` 走 `OtlpLogBridge` 本地查询，未装配桥时返回空列表 |
| SQL / 元数据 / 写操作 | `OpenTelemetryEngine` 为只读数据源：`store` / `execute` / `query` / `update` / `delete` / `meta` 抛 `UnsupportedOperationException`；`getExecutor` / `getDialect` 返回 null |
| 自动埋点 | 无 Java Agent / 字节码增强；Span 需通过 `startSpan(...)`、`scopeSpan(...)`（自动 `makeCurrent`）或 `tracer()` 手动创建 |
| 多实例 Span 互通 | 每个 `OpenTelemetryClient` 持有独立 `TracerProvider`，Span 不互通；SPI 引擎只读 `OpenTelemetryClientHolder` 登记的那一个 |
| 指标的 OTLP 外发 | 未实现：`plugin.logger.opentelemetry.*` 只导出 traces（`/v1/traces`）与日志（`/v1/logs`） |

---

## 8. OTLP 用法

### 8.1 导出到 OTLP/HTTP 后端（SkyWalking OAP / Collector 等）

```yaml
plugin:                   # Spring 自定义配置统一口径：plugin.<业务>.<实际配置>
  logger:
    opentelemetry:
      enabled: true
      service-name: my-app                   # SDK 服务名
      sampler: always_on                     # always_on / always_off / parent_based / trace_id_ratio
      endpoint: http://172.16.9.194:4318     # 基础地址即可，门户会自动补 /v1/traces；留空只保留内存查询
      # 需要认证时（如带 Basic 的 Collector）：
      # public-key: user
      # secret-key: pass
      # compression: gzip
      connector: http                        # 或 skywalking-11.0 / skywalking-10
```

> 该段配置由 `spring-support-logger-opentelemetry-starter` 绑定（本模块不读配置）。

门户行为（`OtlpExporters`）：

- 端点自动补 `/v1/traces`（写到 `/v1/traces` 原样用）；
- 配置 `public-key` / `secret-key` 时自动加 `Authorization: Basic base64(user:pass)`；
- 使用 `BatchSpanProcessor` 后台批量导出（5s / 512 条 / 队列 2048），不阻塞业务线程；
- 只支持 `http/json`；`gRPC` 与 `protobuf` 会显式抛错；
- 启用后本地内存查询关闭（数据走外发，读侧用对应 `OtnlEngine`）。

### 8.2 目标后端与版本兼容（`connector`）

| connector | 适用后端 | 行为 |
|---|---|---|
| `http`（默认） | OpenTelemetry Collector、SkyWalking 11.1+ | 标准 OTLP/HTTP JSON，`POST <endpoint>/v1/traces` |
| `skywalking-11.0` | SkyWalking 11.0.x | 只把 `traceId`/`spanId`/`parentSpanId`（含 link）从十六进制改写为 base64，绕开 11.0.0 的 JSON ID 缺陷；路径不变 |
| `skywalking-10` | SkyWalking 10.x 及更早 | 转成 **Zipkin v2 JSON**，路径改为 `POST <endpoint>/api/v2/spans`（OAP Zipkin 接收端，默认 9411），由 `receiver-zipkin` 落库 |

- **SkyWalking 11.0.x** 必须用 `skywalking-11.0`：11.0.0 把规范要求的 hex ID 当 base64 解码，导入的链路 ID 长度错误；11.1.0 已修复，不要对它启用该模式。
- **SkyWalking 10.x** 只有 OTLP/gRPC、没有 OTLP/HTTP，所以走 Zipkin 转换；目标地址填 Zipkin 接收端（`http://host:9411`），不要填 OAP 的 11800/12800。
- 连接器未注册或加载失败时回落 `http`，不阻断导出（会打 warn）。
- 读侧仍由 `OtnlEngine` 实现决定；本模块只提供 `opentelemetry`（进程内 SDK）一个实现。

