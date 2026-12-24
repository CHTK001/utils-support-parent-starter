模块：utils-support-nats-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-nats-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：NATS 集成 — 链式客户端 `NatsClient`（Core Pub/Sub、JetStream、KV、Object Store）、跨进程消息分发 `NatsDispatcherProvider`、嵌入式核心协议服务端 `NatsServer`、中间件管理面 `NatsClientProvider`（utils-support-nats-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-nats-starter）
- 依赖方向：上游 `utils-support-common-starter`（SPI/契约）、`utils-support-datasource-starter`（`MiddlewareClientProvider` 管理面契约）、`io.nats:jnats`；下游为引入本 starter 的宿主（`spring-support-dispatcher-starter` 按 SPI 名 `nats` 取分发器）
- 边界：只做 NATS 客户端、分发契约实现与可嵌入的核心协议服务端；不做 JetStream 服务端、账号鉴权、TLS 终结与集群路由（这些由官方 nats-server 提供）
- 装配入口：纯库，无 Spring 自动配置；SPI 索引 `META-INF/extensions/com.chua.common.support.network.server.Server`（`nats=`）、`META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider`（`nats=`）、`META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider`（`nats=`）
- 协作契约：提供 `Server`（`nats`）、`MiddlewareClientProvider`（`nats`）、`DispatcherProvider`（`nats`）三个 SPI 实现

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Core Pub/Sub / Request-Reply | 支持 | `NatsClient.publish/subscribe/request`；`NatsServerPortalTest` 真实 jnats 链路 5/5 |
| JetStream / KV / Object Store（客户端） | 支持 | `NatsClient.jetStream/kvStore/objectStore`，需官方 nats-server 开启 JetStream；本模块嵌入式服务端不提供 |
| 跨进程消息分发 | 支持 | `NatsDispatcherProvider`（`@Spi("nats")`），索引 `com.chua.common.support.concurrent.dispatcher.DispatcherProvider` |
| 嵌入式 NATS 核心服务端 | 支持 | `NatsServer`（INFO/CONNECT/PING/PONG/PUB/SUB/UNSUB/MSG，`*`/`>` 通配、队列组、reply-to）；`NatsServerPortalTest` 5/5 |
| 中间件管理面（连接测试 / Stream 与 Subject 浏览） | 支持 | `NatsClientProvider`（`@Spi("nats")`）只读浏览；消息查询与详情不提供（消费会移动位点） |
| JetStream/KV/Object Store 服务端 | 不支持 | 无对应实现；需部署官方 nats-server |
| 账号鉴权 / TLS / 集群路由 | 不支持 | 嵌入式服务端默认接受任意 CONNECT，非回环监听只告警 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.Server | nats | com.chua.nats.support.server.NatsServer | utils-support-nats-starter | 支持 | `@Spi("nats")` + 索引 `META-INF/extensions/com.chua.common.support.network.server.Server` |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | nats | com.chua.nats.support.spi.NatsClientProvider | utils-support-nats-starter | 支持 | `@Spi("nats")` + 索引 `META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider`；真实服务端连接测试 1/1 |
| com.chua.common.support.concurrent.dispatcher.DispatcherProvider | nats | com.chua.nats.support.dispatcher.NatsDispatcherProvider | utils-support-nats-starter | 支持 | `@Spi("nats")` + 索引 `META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider` |
| com.chua.common.support.stream.change.StreamChangeSource | nats-stream | com.chua.nats.support.stream.NatsStreamChangeSource | utils-support-nats-starter | 支持 | `@Spi("nats-stream")` + 索引；NATS JetStream 真实服务端 5/5 |
## 4. 任务：已完成

- ~~弱断言清理：删除 `NatsServerPortalTest.spiIndexesAreDiscoverable`~~（2026-12-24，证据：该方法仅断言三条 classpath 资源非 null；删除后 `NatsServerPortalTest` 保留 5 个真实 NATS 协议/连接测试，Tests run: 5, Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~客户端补齐 `MiddlewareClientProvider`（管理面 Client）与嵌入式 `NatsServer`~~（2026-12-17，证据：`mvn -o test` `NatsServerPortalTest` 5/5：通配订阅、`*` 不跨段、队列组每条一次、request/reply、Provider 连接测试与查询拒绝）
- ~~新增 `nats-stream` JetStream 持久化事件流适配~~（2026-12-23，证据：`NatsStreamChangePortalTest` 真实 nats-server JetStream 5/5；SPI、stream sequence 续读、成功 ack、失败 nak 已验证）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- JetStream/KV/Object Store 服务端与鉴权/集群：明确不做，生产用官方 nats-server；`nats-stream` 只消费已有 JetStream stream

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`com.chua.nats.support.client.NatsClient`、`com.chua.nats.support.dispatcher.NatsDispatcherProvider`、`com.chua.nats.support.server.NatsServer`、`com.chua.nats.support.spi.NatsClientProvider`
- 当前有效口径：SPI 口径 = `ServiceProvider` + `META-INF/extensions` 索引 + `@Spi`，名称规范化大写；嵌入式服务端只实现核心协议；管理面只读浏览
- 易踩坑：jnats 的 `ServerInfo`/`StreamInfo` 在 `io.nats.client.api` 包（不是 `io.nats.client`）；`ProtocolType` 新增 `NATS`
- JetStream 作为事件流的可行性与缺口（2026-12-23 核对）：jnats 2.26.4 带完整 JetStream（流管理、durable push 订阅、`ack`/`nak`、按 `StreamSequence` 位点），**具备实现 `StreamChangeSource` 的条件**；但现有 `NatsClient.StreamOperation.subscribe` 把 consumer 名固定为 `default-consumer` 且回调后自动 `ack`，**按 sequence 精确续读必须直接用原生 `JetStream`/`PullSubscribeOptions`**，不要在这层封装上加参数硬改。
- `NatsStreamChangeSource` 已按上述边界落地：原生 pull durable consumer，位点是消息 metadata 的 `streamSequence` 十进制字符串；`seedPosition(r)` 建立 `startSequence=r+1` 的 consumer；成功回调后 `ack`，失败回调后 `nak`，不改现有 `NatsClient` 自动 ack 封装。
- 最近一次大任务结论：2026-12-24 删除 `NatsServerPortalTest.spiIndexesAreDiscoverable`（仅 classpath 资源非 null），保留的真实链路用例 5/5 全过；2026-12-17 补齐 Client（`MiddlewareClientProvider`）与 Server（核心协议），真实 jnats 门户测试 5/5
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
