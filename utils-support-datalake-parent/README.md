# Utils Support Datalake Parent

数据中台父模块：提供数据接入（Webhook / 被动采集 / DataSync 调度）、管线处理、数据下沉（Sink）、实时订阅与统一查询等数据湖/数据中台能力。CDC/MQTT 作为 `PassiveCollector` 实现由 debezium/mqtt 模块提供。

> 最后构建: 2026-07-17
> Java 25 + Maven 3.9

---

## 系统架构

数据中台是「接入 → 管线 → 下沉 / 实时投递 → 查询」的单向数据面。控制面由 `DatalakeServer` 统一装配；Webhook 是宿主实例化的可选入站，CDC/MQTT 是 `PassiveCollector` 实现（在 debezium/mqtt 模块），查询客户端独立。

### 1. 分层与模块依赖（编译期，按 pom 实测）

```mermaid
graph TD
    subgraph base["基础契约（utils 底层）"]
        COMMON["utils-support-common-starter<br/>ServiceProvider(SPI)、DispatcherProvider<br/>OffsetFlow、Engine / SqlExecutor"]
        CHRONICLE["utils-support-chronicle-starter<br/>ChronicleDispatcherProvider"]
        DATASYNC["utils-support-datasync-starter<br/>utils-support-datasync-agent-starter<br/>DataSyncServer、ReactorDataSyncExecutor"]
    end

    subgraph core["核心（服务端统一装配）"]
        SINK["datalake-sink-starter<br/>SPI 契约 + 数据模型 + 管线引擎<br/>ActiveCollector / PassiveCollector"]
        SUB["datalake-subscribe-starter<br/>Subscriber、Registry、SubscriberChannel"]
        SERVER["datalake-starter<br/>DatalakeServer + CollectorManager + ServiceLookup"]
    end

    subgraph adapters["可选接入 / 查询"]
        HOOK["datalake-webhook-starter<br/>HTTP 入站"]
        QUERY["datalake-query-starter<br/>HTTP 查询客户端 + 只读 Engine"]
    end

    subgraph collectors["被动采集实现（各自模块注册 SPI）"]
        DBC["utils-support-debezium-starter<br/>DebeziumPassiveCollector<br/>SPI: debezium"]
        MQC["utils-support-mqtt-starter<br/>MqttV5PassiveCollector<br/>SPI: mqtt-v5"]
    end

    SERVER --> COMMON
    SERVER --> SINK
    SERVER --> SUB
    SERVER --> CHRONICLE
    SERVER --> DATASYNC
    SINK --> COMMON
    SUB --> COMMON
    SUB -.->|"provided：运行期由服务端/宿主提供"| SINK
    HOOK --> COMMON
    HOOK --> SINK
    QUERY --> COMMON
    DBC -.->|"optional：实现 PassiveCollector"| SINK
    MQC -.->|"optional：实现 PassiveCollector"| SINK
    SERVER -.->|"ServiceLookup / CollectorManager"| DBC
    SERVER -.->|"ServiceLookup / CollectorManager"| MQC
```

| 模块 | compile 依赖 | provided / 三方 | 说明 |
|---|---|---|---|
| sink | common | lombok | 只定义契约与内置实现，不依赖其它 datalake 模块；含 `ActiveCollector` / `PassiveCollector` |
| subscribe | common | sink | 订阅端实现 `RealTimeChannel`，Sink 侧不反向依赖订阅模块 |
| starter | common、sink、subscribe、datasync、datasync-agent、chronicle | — | 装配、`CollectorManager`、`ServiceLookup`（SPI/OSGi/ObjectContext） |
| webhook | common、sink、jackson-databind | lombok | 基于 JDK `com.sun.net.httpserver.HttpServer` |
| query | common | lombok | 只做 HTTP 客户端，类路径不需要 `DataEnvelope` |
| debezium（其它 parent） | common、debezium-embedded、debezium-connector-mysql | sink（optional） | CDC 多库被动采集实现，SPI 名 `debezium` |
| mqtt（其它 parent） | common、paho v3/v5 | sink（optional） | MQTT 5 被动采集实现，SPI 名 `mqtt-v5` |

> CDC / MQTT 不再属于 datalake 模块：它们作为 `PassiveCollector` 实现分别注册在 `utils-support-debezium-starter` / `utils-support-mqtt-starter`，datalake 通过 `ServiceLookup` 发现并按 `CollectorManager` 启停。

### 2. 运行时拓扑

```mermaid
flowchart TB
    subgraph IN["接入层（独立实例化）"]
        direction LR
        WH["WebhookInboundAdapter<br/>JDK HttpServer :8700<br/>POST /api/datalake/webhook/{pipelineId}<br/>/batch 与 /health"]
        DS["DataSync 调度<br/>DatalakeExecutorManager<br/>注回 DefaultDataSyncServer"]
        CL["collect 输出节点<br/>CollectDatalakeExecutor<br/>（宿主 spring-support-collect）"]
        HD["宿主直调<br/>pipelineEngine.execute"]
    end

    subgraph COLL["被动采集实现（SPI）"]
        direction LR
        DBC["DebeziumPassiveCollector<br/>SPI: debezium<br/>MySQL/PostgreSQL/..."]
        MQC["MqttV5PassiveCollector<br/>SPI: mqtt-v5"]
    end

    subgraph CORE["控制面：DatalakeServer（datalake-starter）"]
        BLD["DatalakeServerBuilder<br/>SPI 扫描 DataSink，显式注册优先"]
        PM["PipelineManager<br/>DefaultPipelineManager / JdbcPipelineManager"]
        PE["DefaultPipelineEngine<br/>DSL 编译缓存 + Sink 编译缓存"]
        CMGR["CollectorManager<br/>去重 / 启停 / 绑定源→管线"]
        LOOK["ServiceLookup<br/>SPI / OSGi / ObjectContext / Spring"]
        SM["SinkManager<br/>start/stop 单点隔离"]
        SUBM["SubscriberManager<br/>SubscriberRegistry 门面"]
        OFL["OffsetFlow<br/>默认文件存储，可换 OffsetStore"]
        DISP["DispatcherProvider<br/>默认 Chronicle，仅 DataSync 使用"]
    end

    subgraph SINKL["下沉层：DataSink（SPI）"]
        direction LR
        SLOG["LogSink<br/>type=log"]
        SSTAT["StatisticSink<br/>type=statistic"]
        SJDBC["JdbcSink<br/>type=jdbc"]
        SRT["RealTimeSink<br/>type=realtime"]
    end

    subgraph SUBS["实时投递：RealTimeChannel（SPI）"]
        CHS["通道列表<br/>按实现类去重"]
        SCH["SubscriberChannel<br/>@Spi(subscriber)"]
        REG["SubscriberRegistry<br/>topic 交集过滤"]
        SVR["Subscriber.onPush(PushPayload)<br/>成功后 advance offset"]
    end

    subgraph QRY["查询面（API 服务端不在本仓库）"]
        QE["HttpDatalakeQueryEngine<br/>Engine + SqlExecutor，只读"]
        QC["DefaultDatalakeHttpClient<br/>POST /query，text/plain"]
        QAPI["数据湖 API 服务端<br/>返回 JSON 数组行"]
    end

    WH --> PE
    DS --> PE
    CL --> PE
    HD --> PE
    DBC --> CMGR
    MQC --> CMGR
    CMGR --> PE
    LOOK --> CMGR
    BLD --> PM
    BLD --> PE
    BLD --> CMGR
    PM --> PE
    PE --> SLOG
    PE --> SSTAT
    PE --> SJDBC
    PE --> SRT
    SRT --> CHS
    CHS --> SCH
    SCH --> REG
    REG --> SVR
    SVR --> OFL
    SUBM -.-> REG
    DISP -.-> DS
    QE --> QC
    QC --> QAPI
```

### 3. 管线执行与状态（DefaultPipelineEngine）

```mermaid
sequenceDiagram
    autonumber
    participant IN as 接入适配器 / 宿主
    participant PE as DefaultPipelineEngine
    participant PM as PipelineManager
    participant SK as DataSink

    IN->>PE: execute(pipelineId, DataEnvelope)
    PE->>PE: envelope 为空直接返回
    PE->>PM: getCompiledPipeline(id)
    alt 编译缓存未命中
        PM->>PM: Json.fromJson(dsl) 并回填缓存
    end
    PM-->>PE: PipelineConfig
    Note over PE: 无 default 阶段 / DSL 缺失 → 直接返回，state 不变
    PE->>PE: 读 sinkCompileCache，未命中 compileSinks
    loop 按 DSL 顺序
        PE->>SK: write(envelope, config)
        SK-->>PE: true → SINK_OK / false 或异常 → SINK_FAIL
        PE->>PE: addTrace + setState
    end
    Note over PE: 单个 Sink 失败不中断其余；<br/>state 只保留最后一次结果，<br/>整条是否全部成功要看 trace 计数
```

关键行为（源码实测）：

| 场景 | 行为 |
|---|---|
| `envelope == null` | 直接返回，不产生 trace |
| 管线 DSL 不存在 / 解析失败 / 无 `default` 阶段 | 直接返回，`state` 保持原值 |
| 某个 `sink[].type` 缺失或未注册 | 跳过该 Sink，本次编译标记为「不完整」且**不写缓存**，晚注册后下次执行自动生效 |
| 阶段声明了 Sink 但一个都没解析到 | 追加 `[Sink][ERROR] no sink resolved` 并置 `SINK_FAIL` |
| 单条数据命中多个 Sink | 依次执行；`state` 会被后续 Sink 覆盖，判断整条结果应看 trace 中 `[Sink] written to type=` 数量与是否存在 `[Sink][ERROR]`（`CollectDatalakeExecutor` 即按此判定） |

### 4. 实时投递与订阅（至少一次）

```mermaid
sequenceDiagram
    autonumber
    participant PE as DefaultPipelineEngine
    participant RTS as RealTimeSink
    participant CH as RealTimeChannel
    participant REG as SubscriberRegistry
    participant SUB as Subscriber
    participant OF as OffsetFlow

    PE->>RTS: write(envelope, config)
    Note over RTS: topics 以 log 开头 → 视为日志型，直接返回 true
    RTS->>RTS: 取通道列表；为空则 SPI 重新发现并按实现类去重
    RTS->>CH: deliver(envelope) 逐个通道
    CH->>REG: SubscriberChannel.dispatch(envelope)
    REG->>REG: topics 过滤（空订阅 = 全量；非空需交集）
    REG->>SUB: onPush(PushPayload.of(id, envelope))
    SUB->>SUB: consumer.accept(envelope)
    SUB->>OF: advance() 仅在消费成功后推进
    Note over REG,OF: 单个订阅器抛异常只影响自己，位点不推进、可重投
    Note over RTS: 无通道或全部拒收 → false → 引擎记 SINK_FAIL
```

补充口径：

- `PushPayload.offset` 取 `envelope.timestamp`（受理时刻，毫秒），不是队列偏移号；`pushBatch` 内部 `concatMap` 串行消费，避免快的先推进位点。
- 实时通道按 `channel.getClass().getName()` 去重：同一实现可能同时被「SPI 文件登记名」和「注解别名」解析出来，不去重会重复投递。
- **topic 路由现状**：只有 collect 输出节点会写 `topics=collect`；Webhook / MQTT / CDC / DataSync 构造的信封都不带 topics。因此声明了 topics 的订阅器收不到这些入口的数据，只有全量订阅器（空 topics）能收到。

### 5. 缓存与失效

| 缓存 | 位置 | 写入时机 | 失效条件 |
|---|---|---|---|
| DSL 原文 `store` | `DefaultPipelineManager` | `savePipeline` | `deletePipeline` |
| 编译后 `PipelineConfig` | `DefaultPipelineManager.compiledCache` | `savePipeline` 同步编译；读未命中时回填 | `deletePipeline` / `clearCompiledCache()` |
| Sink 编译数组 | `DefaultPipelineEngine.sinkCompileCache` | 首次 `execute` 且全部 Sink 已解析 | 重新 `savePipeline` 触发 `invalidateSinkCache`；`invalidateAllSinkCache()` |
| 实时通道列表 | `RealTimeSink.channels`（volatile） | 首次 `start()`；运行期列表为空时重发现 | 无显式失效（SPI 动态增删依赖「列表为空」重建） |

`JdbcPipelineManager` 在上述内存缓存之上做写穿：`savePipeline`/`deletePipeline` 先落库（失败即抛，内存不产生幻影数据），再更新内存；构造时建表并全表预载，数据库不可达时**降级为纯内存**并记录 error（不阻断启动）。

### 6. 生命周期

```text
DatalakeServerBuilder.build()
  ├─ pipelineManager 缺省 → new DefaultPipelineManager()
  ├─ dispatcher 缺省 → ChronicleDispatcherProvider(dataPath=datalake-dispatch).start()
  ├─ offsetFlow 缺省 → OffsetFlow.create().start()
  ├─ SPI 扫描 DataSink → putIfAbsent(type, sink)（显式 registerSink 优先）
  ├─ new DefaultPipelineEngine(manager, sinkRegistry, dispatcher)
  ├─ new SinkManager(sinkRegistry) / new SubscriberManager()
  └─ DataSyncServer 是 DefaultDataSyncServer 时：
       DatalakeExecutorManager(engine, sinkRegistry, dispatcher) → setExecutorManager

DatalakeServer.start()  幂等：SinkManager.start → SubscriberManager.start → apiServer.start（未注入则不开端口）
DatalakeServer.stop()   幂等：apiServer.stop → SubscriberManager.stop（清空注册表）→ SinkManager.stop
                              → dispatcher.close → offsetFlow.close
```

### 7. 查询面

`datalake-query-starter` 是**只读**适配器，不参与数据面：

```text
HttpDatalakeQueryEngine（实现 Engine）
  └─ HttpSqlExecutor（实现 SqlExecutor）
       └─ DefaultDatalakeHttpClient
            └─ POST {baseUrl}/query  (Content-Type: text/plain)
                 └─ 响应必须是 JSON 数组，每个元素是对象 → List<Map<String,Object>>
```

- `addDataSource` / `store` / Lambda 增删改 / `meta()` 一律 `UnsupportedOperationException`；`supportsMeta=false`、`getDialect=null`。
- `?` 绑定参数与 `batch` 被显式拒绝（端点没有参数通道）；`queryPage` 是**整表取回后客户端切片**，`total` 为实际行数。
- 非 2xx 抛 `IOException`（响应体回显 ≤512 字符）；响应不是 JSON 数组抛 `IllegalArgumentException`，不会用空列表冒充「没有数据」。

### 8. 与宿主的关系

本仓库只提供数据面与服务端装配，**不注册任何 HTTP 端口**（除 Webhook 适配器自身监听的 8700）。Spring 宿主分三层：

- **数据湖独立宿主**：`spring-support-api-starter` 的 `spring-api-support-datalake-starter`（`DatalakeApplication`，默认端口 18196）→ `spring-support-parent-starter/spring-support-datalake-starter` → 本仓库的 starter/sink/subscribe；`datalake.enabled=true` 时装配 `DatalakeServer` 与 `/v2/datalake/**` 管理端点。
- **数据抓取**：`spring-support-collect-starter`（`/v2/collect/**`）通过 `datalake` 输出节点投递，不共享数据湖进程状态。
- **数据源中心**：`spring-support-datapool-starter` 直接依赖 common 的 `PolledDirectory` 契约与 `utils-support-debezium-starter`（CDC 实现）做同步任务，**不依赖本仓库（datalake）任何模块**；方向是 datapool → common/debezium，datalake 不依赖 datapool。

> 即：datapool 与 datalake 没有依赖关系；CDC 同步复用底层 `PolledDirectory`，不是数据湖宿主依赖。

扩展点（详见[扩展插件的实现和集成](#扩展插件的实现和集成)）：`DataSink`（数据下沉）、`RealTimeChannel`（实时投递通道）、`ActiveCollector`（主动采集）、`PassiveCollector`（被动采集，CDC/MQ）、`Subscriber`（业务订阅器）。类级细节、失败语义与各适配器字段见 [`架构图.md`](docs/架构图.md)。

> 口径说明：当前版本引擎执行「受理 → Sink 投递」主链路；管线 DSL 中的
> `filter` / `parser` / `cleaner` / `standardizer` 为预留扩展位，暂不参与执行。
> `DispatcherProvider` 只用于 DataSync 的跨进程 topic（Chronicle），`DefaultPipelineEngine` 的 dispatcher 参数当前保留未用；Sink 不经 dispatcher 发布。
> 内置 4 个 Sink 的 `getDataSource()` 均返回 `null`，本仓库不做 Calcite 聚合；查询面由外部 API 服务端提供。

## 数据接入方式

| 方式 | 入口 | 方向 | 说明 |
|---|---|---|---|
| **Webhook 推送** | `WebhookInboundAdapter` | 外部 → 服务端 | `POST /api/datalake/webhook/{pipelineId}`（单条）与 `/batch`（批量）；应答状态码反映管线真实结果（`SINK_OK` 才是 200）。默认只绑 `127.0.0.1`，对外暴露必须配 `token` |
| **被动采集（CDC / MQ）** | `PassiveCollector`（SPI） | 数据源 → 服务端 | 实现由 `utils-support-debezium-starter`（`debezium`）与 `utils-support-mqtt-starter`（`mqtt-v5`）注册；`CollectorManager` 发现后 `start()`，事件经 `DataHandler` 进管线 |
| **DataSync 调度** | `DatalakeExecutorManager` | 服务端内部 | 注入 `DefaultDataSyncServer`，与数据湖共享 `DispatcherProvider`（Chronicle topic：服务端 `server-{agentId}`、客户端 `consumer-{agentId}-{sinkId}`） |
| **采集引擎输出** | `CollectDatalakeExecutor`（宿主 `spring-support-collect`） | 服务端内部 | 采集节点把对象/集合逐条投递到已保存管线，按 trace 校验每个 Sink 都成功；`topics=collect` |
| **宿主直调** | `PipelineEngine.execute(pipelineId, envelope)` | 进程内 | 宿主业务代码直接构造 `DataEnvelope` 投递 |

### 被动采集器的装配

CDC / MQTT 不再是 datalake 模块。它们实现 `PassiveCollector`，注册在各自模块：

| 实现 | 模块 | SPI 名 | 依赖 |
|---|---|---|---|
| `DebeziumPassiveCollector` | `utils-support-debezium-starter` | `debezium` | `datalake-sink-starter`（optional）、Debezium connector（mysql/postgres/oracle/sqlserver） |
| `MqttV5PassiveCollector` | `utils-support-mqtt-starter` | `mqtt-v5` | `datalake-sink-starter`（optional）、Paho v5 |
| `HttpInboundCollector` | `spring-support-datalake-starter` | `HTTP` | Spring Bean；数据经 `POST /v2/datalake/ingest/{source}` 投喂 |

宿主通过 `ServiceLookup` 选择来源：SPI（默认）、`OsgiServiceLookup`（运行时安装/卸载）、`ObjectContextServiceLookup`、Spring（`SpringServiceLookup`）。需要构造参数的实现（Debezium/MQTT）直接编程注册：

```java
PassiveCollector collector = new DebeziumPassiveCollector(
        "debezium", "cdc-order", props, startPosition, offsetListener);

DatalakeServer server = DatalakeServerBuilder.builder()
        .serviceLookup(new OsgiServiceLookup(launcher)) // 或 ObjectContext / Spring
        .collector(collector)                            // 构造参数实现走这里
        .build();
server.start();

// 采集器由 CollectorManager 发现并启动；源→管线映射由宿主绑定
server.getCollectorManager().bind("order_db.t_order", "order-pipeline");
```

`CollectorManager` 按 `实现类名#protocol` 去重；`start()` 后每 5 秒自动 `refresh()` 一次（OSGi 安装/卸载自动对账），也可手动 `POST /v2/datalake/collectors/refresh`。

## 模块结构

```
utils-support-datalake-parent
├── 核心（由 DatalakeServer 统一装配）
│   ├── utils-support-datalake-sink-starter      ← SPI 契约 + 数据模型 + 管线引擎 + 4 个内置 Sink
│   ├── utils-support-datalake-subscribe-starter ← 订阅端（Subscriber / Registry / Channel）
│   └── utils-support-datalake-starter           ← 服务端装配（DatalakeServer/Builder、SinkManager、SubscriberManager、CollectorManager）
└── 可选接入 / 查询
    ├── utils-support-datalake-webhook-starter   ← Webhook HTTP 入站适配器
    └── utils-support-datalake-query-starter     ← 查询客户端与 HTTP 查询引擎
```

CDC / MQTT 不是 datalake 模块：
- `utils-support-debezium-starter` 的 `DebeziumPassiveCollector`（SPI `debezium`）
- `utils-support-mqtt-starter` 的 `MqttV5PassiveCollector`（SPI `mqtt-v5`）
二者实现 `datalake-sink-starter` 的 `PassiveCollector`，由 `CollectorManager` 通过 `ServiceLookup` 发现。

### 工业协议主动采集器（随本父模块发布）

| 模块 | 协议 / SPI | 说明 |
|---|---|---|
| `utils-support-datalake-sink-s7-starter` | S7comm（`s7`） | ISO-on-TCP 读取 DB/M/I/Q 区，`ActiveCollector` |
| `utils-support-datalake-sink-bacnet-starter` | BACnet/IP（`bacnet`） | Who-Is / ReadProperty 轮询 |
| `utils-support-datalake-sink-opcua-starter` | OPC UA（`opcua`） | Milo 客户端按节点读取 |
| `utils-support-datalake-sink-dnp3-starter` | DNP3（`dnp3`） | 主站 Class 0 静态数据读取 |
| `utils-support-datalake-sink-rfid-starter` | RFID（`rfid`） | TCP/串口读写器盘存与读写 |
| `utils-support-datalake-sink-modbus-starter` | Modbus（`modbus`） | TCP/UDP/RTU/ASCII 客户端与服务端；主动/被动采集 |

这些模块只依赖 `utils-support-common-starter` 与 `datalake-sink-starter`（provided），协议实现不依赖服务端装配模块。

编写扩展实现只需依赖 `utils-support-datalake-sink-starter` 中的 SPI 契约，无需依赖服务端装配模块。

## 端到端数据流

```text
外部数据 / 进程内数据
  → 接入（Webhook / PassiveCollector / DataSync / collect / 宿主直调）
  → DataEnvelope { parsed, pipelineId, topics, timestamp, traceId, trace }
  → DefaultPipelineEngine.execute(pipelineId, envelope)
  → 按 DSL 顺序逐个 DataSink.write()
       ├─ jdbc      → 参数化 INSERT（表名/列名白名单，值全部占位符绑定）
       ├─ log       → 日志输出（审计）
       ├─ statistic → 内存 LongAdder 计数（total / countOf）
       └─ realtime  → RealTimeChannel(S) → SubscriberRegistry → Subscriber
  → 存储型 Sink 可经 getDataSource() 暴露数据源（当前 4 个内置实现均返回 null）
```

- `DataEnvelope` 携带 `parsed`（业务数据）、`pipelineId`、`topics`（路由过滤，`log` 前缀视为日志型）、`timestamp`（受理时刻，即订阅 offset 取值）、`traceId` 与 `trace` 轨迹。
- 单个 Sink 失败不影响其余 Sink；`write` 返回 `false` 或抛异常记为 `SINK_FAIL`。
- 订阅器必须登记进 `SubscriberRegistry` 才会被投递链路命中；投递失败位点不推进。
- 管线执行与订阅投递的时序、缓存与失败语义见上文「系统架构 §3、§4」。

## 模块说明

| 模块 | 说明 |
|---|---|
| **utils-support-datalake-sink-starter** | SPI 契约（`DataSink` / `AccessSink` / `RealTimeChannel` / `ActiveCollector` / `PassiveCollector` / `PipelineEngine` / `PipelineManager`）、数据模型、`DefaultPipelineEngine` 与管线管理器、4 个内置 Sink |
| **utils-support-datalake-starter** | 服务端装配：`DatalakeServer` / `DatalakeServerBuilder`、`SinkManager` / `SubscriberManager` / `CollectorManager`、`ServiceLookup`（SPI/OSGi/ObjectContext）、`DatalakeExecutorManager` |
| **utils-support-datalake-webhook-starter** | HTTP 入站适配器（单条/批量推送、健康检查、token 校验）；宿主实例化，自带 JDK HttpServer |
| **utils-support-datalake-subscribe-starter** | 订阅端：`Subscriber` / `SubscriberRegistry` / `SubscriberChannel`（`RealTimeChannel` 默认实现）/ `RealTimeDatalakeSubscriber` |
| **utils-support-datalake-query-starter** | 查询：`DatalakeHttpClient` / `HttpDatalakeQueryEngine`（实现通用 `Engine` 接口，经 HTTP 调数据湖 API 服务端） |

> CDC 实现见 `utils-support-debezium-starter`（`DebeziumPassiveCollector`，SPI `debezium`）；
> MQTT 实现见 `utils-support-mqtt-starter`（`MqttV5PassiveCollector`，SPI `mqtt-v5`）。
> 两者只依赖 `PassiveCollector` 契约（optional），不依赖 `datalake-starter`。

## 关键 SPI 接口

### DataSink — 数据下沉

```
com.chua.datalake.support.spi.sink.DataSink
  ├── type()                     Sink 类型名，即 DSL sink[].type（如 "jdbc"）
  ├── start() / stop()           生命周期
  ├── write(envelope, config)    写入一条数据；false/异常 = SINK_FAIL
  └── getDataSource()            关联数据源；纯转发型返回 null
```

### AccessSink — 访问型 Sink 标记

```
com.chua.datalake.support.spi.sink.AccessSink（仅标记，继承 DataSink）
  标记「无落盘、即时处理」型 Sink：getDataSource() 返回 null，
  SinkManager.storeSinks() 会排除它们；引擎仍按 DSL 顺序直接调用 write()。
  内置 LogSink / RealTimeSink / StatisticSink 均属此类。
```

### RealTimeChannel — 实时投递通道

```
com.chua.datalake.support.spi.realtime.RealTimeChannel
  ├── name()                     通道名
  └── deliver(envelope)          投递一条数据；false = 通道拒收
```

### ActiveCollector — 主动采集器（协议扩展点）

```
com.chua.datalake.support.spi.collection.ActiveCollector
  ├── protocol() / defaultPort()          协议名 / 默认端口
  ├── start(port) / stop() / isRunning()  生命周期
  ├── registerMapping(topic, pipelineId)  topic → 管线映射
  ├── unregisterMapping(topic) / getMappings() / subscribedTopics()
  ├── setHandler(DataHandler)             注入数据处理器
  └── getStatus()                         状态键值对

com.chua.datalake.support.spi.collection.DataHandler
  └── handle(pipelineId, envelope)        采集数据进入管线
```

### PassiveCollector — 被动采集器（CDC / MQ）

```
com.chua.datalake.support.spi.collection.PassiveCollector
  ├── protocol()                          协议名（DEBEZIUM / MQTT-V5）
  ├── supports(databaseProduct)           按库产品路由；MQ 返回 false
  ├── start() / stop() / isRunning()      生命周期
  ├── drain(timeoutMillis)                停止前排空在途事件
  ├── registerMapping(source, pipelineId) 表名/topic → 管线映射
  ├── unregisterMapping(source) / getMappings() / subscribedSources()
  ├── setHandler(DataHandler)             注入数据处理器（DataEnvelope）
  └── getStatus()                         状态（含 offset / eventCount）

内置实现（不在本仓库）：
  utils-support-debezium-starter  → DebeziumPassiveCollector（SPI debezium）
  utils-support-mqtt-starter      → MqttV5PassiveCollector（SPI mqtt-v5）
```

### PipelineEngine / PipelineManager / PipelineConfig — 管线

```
com.chua.datalake.support.spi.pipeline.PipelineEngine
  └── execute(pipelineId, envelope)       执行一条管线

com.chua.datalake.support.spi.pipeline.PipelineManager
  └── savePipeline / getPipeline / deletePipeline / pipelineIds

管线 DSL 结构（PipelineConfig）：
{
  "id": "pipeline-001",
  "stages": {
    "default": {
      "filter": [{"name": "null-filter"}],
      "parser": [{"name": "json"}],
      "sink": [{"type": "jdbc", "table": "t_event"}, {"type": "realtime"}]
    }
  }
}
```

### Subscriber — 订阅器（subscribe-starter）

```
com.chua.datalake.support.subscriber.Subscriber
  ├── subscriberId()             唯一标识
  ├── topics()                   订阅主题集合；空 = 接收全部
  └── onPush(PushPayload)        推送一条数据；抛异常则位点不推进、可重投
```

## 扩展插件的实现和集成

### 1. 扩展点总览

| 扩展点 | 接口（包 `com.chua.datalake.support.spi`） | 触发时机 | 内置实现 |
|---|---|---|---|
| 数据下沉 | `sink.DataSink`（或 `sink.AccessSink`） | 管线投递阶段，按 DSL `sink[].type` 匹配 | `log` / `statistic` / `realtime` / `jdbc` |
| 实时通道 | `realtime.RealTimeChannel` | `RealTimeSink` 收到数据后遍历所有通道 | `subscriber`（订阅端内置） |
| 主动采集 | `collection.ActiveCollector` + `collection.DataHandler` | 自定义协议接入（主动轮询/监听外部数据源） | — |
| 被动采集 | `collection.PassiveCollector` + `collection.DataHandler` | CDC/MQ 订阅，事件推给管线 | 由 debezium-starter（`debezium`）、mqtt-starter（`mqtt-v5`）注册 |
| 业务订阅 | `subscribe.Subscriber`（subscribe-starter） | 通道投递时按 topics 路由 | `AbstractDatalakeSubscriber` / `RealTimeDatalakeSubscriber` |

### 2. 注册机制

扩展实现通过 common-starter 的 `ServiceProvider`（SPI）发现，有两条路径：

**路径 A：`META-INF/extensions` 登记文件（推荐；Spring 自动装配宿主下请走此路径）**

1. 实现 SPI 接口并标注 `@Spi("名称")`（名称即 DSL 中的 `type`），类需提供无参构造；
2. 在自己模块的 `src/main/resources/META-INF/extensions/<SPI 接口全限定名>` 文件中追加实现类全限定名（每行一个，支持 `别名=全限定名`）；
3. `DatalakeServerBuilder.build()` 构建期执行 `ServiceProvider.of(DataSink.class)` 扫描，把全部实现注册进 Sink 注册表（`putIfAbsent`，手工注册优先）。

```
# 文件：src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink
com.chua.datalake.support.sink.LogSink
com.chua.datalake.support.sink.StatisticSink
com.chua.datalake.support.sink.RealTimeSink
com.chua.datalake.support.sink.JdbcSink
com.example.datalake.ElasticsearchSink      ← 新增一行
```

> ⚠️ 只加 `@Spi` 注解而不建登记文件：编译通过，但运行期静默不注册——管线按 type
> 找不到 Sink 时引擎不写编译缓存，该 Sink 永不生效。登记文件是 git 跟踪的源码资源，
> 编译期不会为纯 `@Spi` 类自动生成索引。

**路径 B：编程注册（自建服务端时）**

不经 Spring 自动装配、自行构建服务端时，可在 `build()` 之前注册：

```java
DatalakeServer server = DatalakeServerBuilder.builder()
        .registerSink(new ElasticsearchSink())   // 手工注册，优先于 SPI 扫描
        .build();
server.start();
```

### 3. 自定义 Sink（数据下沉）

```java
@Spi("es")
public class ElasticsearchSink implements DataSink {

    @Override
    public String type() {
        return "es";                       // DSL 中 sink[].type = "es"
    }

    @Override
    public void start() {
        // 服务端启动时回调：初始化客户端、连接池等
    }

    @Override
    public void stop() {
        // 服务端停止时回调：释放资源
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        // envelope.getParsed() = 业务数据
        // config = DSL 中该 sink 节点除 type 外的键值，
        //          如 {"type":"es","index":"logs-2026"} → config = {"index":"logs-2026"}
        // 返回 false 或抛异常 = SINK_FAIL（记入统计与 trace，不影响其余 Sink）
        return true;
    }

    @Override
    public EngineDataSource<?> getDataSource() {
        return null;   // 纯转发型返回 null；需要被查询的落盘型 Sink 应返回有效数据源
    }
}
```

DSL 挂载示例（经 `POST /v2/datalake/pipelines` 保存，请求体 `{"id": "...", "dsl": "..."}`）：

```json
{
  "id": "pipeline-es-001",
  "stages": {
    "default": {
      "sink": [
        {"type": "es", "index": "logs-2026"},
        {"type": "realtime"}
      ]
    }
  }
}
```

选型口径：

- **落盘/可查**（要参与查询链路）→ 实现 `DataSink` 并返回有效 `getDataSource()`（参考 `JdbcSink`）；
- **即时转发**（日志审计、推送等，无落盘）→ 实现 `AccessSink`，自动绑定 topic `#` 感知全量数据（参考 `LogSink`）。

### 4. 自定义实时通道（RealTimeChannel）

`RealTimeSink` 本身不决定数据去向，只把数据交给所有已登记的 `RealTimeChannel`；内置的 `SubscriberChannel` 投递给订阅器，第三方可再加 WebSocket / SSE / HTTP 回调等通道：

```java
@Spi("ws-push")
public class WebSocketPushChannel implements RealTimeChannel {

    @Override
    public String name() {
        return "ws-push";
    }

    @Override
    public boolean deliver(DataEnvelope envelope) {
        // 推送给 WebSocket 在线会话；无人接收或发送失败返回 false
        return WebSocketHub.broadcast(envelope.getParsed());
    }
}
```

登记文件：`META-INF/extensions/com.chua.datalake.support.spi.realtime.RealTimeChannel` 追加一行。

注意：管线声明了 `"type": "realtime"` 且所有通道都拒收时，该条数据记 `SINK_FAIL`，不会静默丢弃。

### 5. 自定义采集协议（ActiveCollector + DataHandler)

需要接入新协议（自建 TCP 上报、第三方 API 轮询等）时实现 `ActiveCollector`：

```java
public class MyProtocolCollector implements ActiveCollector {

    private final Map<String, String> mappings = new ConcurrentHashMap<>();
    private volatile DataHandler handler;
    private volatile boolean running;

    @Override public String protocol() { return "MYPROTO"; }
    @Override public int defaultPort() { return 9100; }

    @Override
    public void start(int port) throws Exception {
        // 监听端口或启动轮询线程；每收到一条数据：
        String pipelineId = mappings.get(topic);
        DataEnvelope envelope = DataEnvelope.builder()
                .parsed(payload)                 // Map<String, Object> 业务数据
                .pipelineId(pipelineId)
                .timestamp(System.currentTimeMillis())
                .topics(Set.of(topic))           // 可选：用于订阅端路由
                .build();
        handler.handle(pipelineId, envelope);    // 交给管线执行
        running = true;
    }

    @Override public void stop() { running = false; /* 释放监听 */ }
    @Override public boolean isRunning() { return running; }

    @Override public void registerMapping(String topic, String pipelineId) { mappings.put(topic, pipelineId); }
    @Override public void unregisterMapping(String topic) { mappings.remove(topic); }
    @Override public Map<String, String> getMappings() { return Collections.unmodifiableMap(mappings); }
    @Override public Set<String> subscribedTopics() { return Collections.unmodifiableSet(mappings.keySet()); }
    @Override public void setHandler(DataHandler handler) { this.handler = handler; }
    @Override public Map<String, Object> getStatus() { return Map.of("running", running, "mappings", mappings.size()); }
}
```

`DataHandler` 由服务端注入（`setHandler`），实现方是管线管理器的适配层；采集器内部只负责「连接数据源 + 包装 `DataEnvelope` + 调 `handler.handle`」。`DebeziumPassiveCollector`（debezium-starter）/ `MqttV5PassiveCollector`（mqtt-starter）是「被动源 → DataEnvelope → PipelineEngine」的现成参照；`WebhookInboundAdapter` 是主动 HTTP 入站参照。

### 6. 接入业务订阅器（Subscriber）

消费实时数据的业务方实现 `Subscriber`，并**登记**进 `SubscriberRegistry`（经 `SubscriberManager` 转发登记，或启动时显式注册）：

```java
@Component
public class AlarmSubscriber implements Subscriber {

    @Override
    public String subscriberId() {
        return "alarm-sub-001";
    }

    @Override
    public Set<String> topics() {
        return Set.of("alarm");          // 空集合 = 接收全部主题
    }

    @Override
    public void onPush(PushPayload payload) {
        // 处理失败请抛异常：位点不推进，该条数据可重投
    }
}
```

关键约束：只在本地 `new` 出来、未登记的订阅器收不到任何数据。`PushPayload` 的 offset 取自 `DataEnvelope.timestamp`，由 `OffsetFlow` 持久化。订阅端可参考 `AbstractDatalakeSubscriber` / `RealTimeDatalakeSubscriber`。

### 7. Spring 宿主集成

1. **引入依赖**：宿主按需依赖 `utils-support-datalake-starter`（服务端核心）与 `webhook` / `mqtt` / `cdc` / `subscribe` / `query` 子模块；
2. **开启开关**：宿主配置 `datalake.enabled=true`，由 `spring-support-parent-starter` 的 `spring-support-datalake-starter`（`DatalakeManageAutoConfiguration`）构建并同步启动 `DatalakeServer`（不注入 API 服务端、不开设独立 HTTP 端口；需要查询面时经 `DatalakeServerBuilder.apiServer(Server)` 自行注入）；
3. **管线落库**：宿主存在 `DataSource` 且未自定义 `PipelineManager` 时，`DatalakeManageAutoConfiguration` 自动装配 `JdbcPipelineManager`，管线配置落库 `sys_datalake_pipeline`，重启不丢；
4. **管理端点**：`DatalakeManageController` 暴露 `/v2/datalake/**`（鉴权走宿主统一接口鉴权）：
   - `GET /v2/datalake/pipelines`、`GET /v2/datalake/pipelines/{id}` — 管线查询（含 DSL 原文与运行计数）
   - `POST /v2/datalake/pipelines`、`DELETE /v2/datalake/pipelines/{id}` — 管线保存/删除（保存前做 DSL 解析校验，删除同步清编译缓存）
   - `GET /v2/datalake/stats` — StatisticSink 累计吞吐、管线/订阅器/Sink 数量与单管线计数
   - `GET /v2/datalake/subscribers` — 已登记订阅器清单
   - `GET /v2/datalake/sinks` — 已注册 Sink 清单（类型 + 是否带数据源）
5. **自定义扩展**：Sink / RealTimeChannel 经 `META-INF/extensions` 登记后即被自动装配的服务端扫到；Spring 容器里的普通 Bean **不会**自动注册为 Sink——要么走 SPI 登记文件，要么自建 `DatalakeServer` Bean 时用 `DatalakeServerBuilder.registerSink()` 编程注册。

## 外部集成

| 中间件 | 集成点 | 说明 |
|---|---|---|
| Chronicle | `ChronicleDispatcherProvider`（默认） | Builder 内部按 `dataPath` 创建并 `start()`；只用于 DataSync 的跨进程 topic，不参与 Sink 投递 |
| Kafka / RabbitMQ | `utils-support-kafka-starter` / `-rabbitmq-starter` | **未接入本仓库**：`DatalakeServerBuilder` 没有 dispatcher setter；管线执行直接调用 Sink，不经 DispatcherProvider |
| MQTT | `MqttV5PassiveCollector`（utils-support-mqtt-starter，SPI `mqtt-v5`） | 实现 `PassiveCollector`，订阅 Broker → `DataEnvelope` → 管线 |
| MySQL / PostgreSQL | `DebeziumPassiveCollector`（utils-support-debezium-starter，SPI `debezium`）+ `JdbcSink` / `JdbcPipelineManager` | 多库 CDC 接入、数据落盘、管线配置持久化 |
| HTTP | `WebhookInboundAdapter`（datalake-webhook-starter） | 外部系统推送 |
| 数据同步 | `DataSyncServer` + `DatalakeExecutorManager` | 与 datasync 共享 Chronicle DispatcherProvider 与执行器 |
| 查询 | `DatalakeHttpClient` / `HttpDatalakeQueryEngine`（datalake-query-starter） | 实现通用 `Engine` 接口，经 HTTP 走数据湖 API |

## 参考实现

| 想了解 | 看这个类 |
|---|---|
| 最简 Sink（AccessSink，无落盘，仅打印） | `com.chua.datalake.support.sink.LogSink` |
| 存储型 Sink（表名/列名白名单 + 参数化写入） | `com.chua.datalake.support.sink.JdbcSink` |
| 实时投递链路 | `RealTimeSink` → `SubscriberChannel` → `SubscriberRegistry` |
| DSL 编译缓存与 Sink 投递语义 | `com.chua.datalake.support.engine.DefaultPipelineEngine` |
| HTTP 推送接入 | `com.chua.datalake.support.webhook.WebhookInboundAdapter` |
| 被动采集（CDC） | `com.chua.debezium.support.collector.DebeziumPassiveCollector`（debezium-starter） |
| 被动采集（MQTT 5） | `com.chua.mqtt.support.collector.MqttV5PassiveCollector`（mqtt-starter） |
| 采集器发现与启停 | `com.chua.datalake.support.manager.CollectorManager` |
