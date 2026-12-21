# utils-support-network-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 30 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Filter["Filter · 5"]
  L_Client["Client · 3"]
  L_Filter -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Filter | 5 |
| Client | 3 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_common_support_network["com.chua.common.support.network · 18"]
  P_com_chua_vertx_support_server["com.chua.vertx.support.server · 6"]
  P_com_chua_netty_support_server["com.chua.netty.support.server · 3"]
  P_com_chua_vertx_support_agent["com.chua.vertx.support.agent · 1"]
  P_com_chua_vertx_support_client["com.chua.vertx.support.client · 1"]
  P_com_chua_vertx_support_source["com.chua.vertx.support.source · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.network.client.spi.HttpClientExecutor` | 0 | utils-support-core-parent/utils-support-network-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.client.spi.HttpClientExecutor |
| extensions | `com.chua.common.support.network.server.filter.ServerFilter` | 11 | utils-support-core-parent/utils-support-network-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter |
| extensions | `com.chua.common.support.network.server.SyncServer` | 0 | utils-support-core-parent/utils-support-network-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.SyncServer |
| extensions | `com.chua.common.support.network.sync.SyncClient` | 0 | utils-support-core-parent/utils-support-network-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.sync.SyncClient |
| services | `com.chua.common.support.network.server.Server` | 4 | utils-support-core-parent/utils-support-network-starter/src/main/resources/META-INF/services/com.chua.common.support.network.server.Server |

## 3A. Server 能力架构图（源码族与实测边界）

```mermaid
flowchart TD
  SPI["L1 · Server SPI / ServerBuilder"] --> IMPL["L2 · Server 实现族\nHTTP / TCP-UDP帧 / WebSocket / Proxy / Sync / 协议专用"]
  IMPL --> COMMON["L3 · 公共协议能力\nAbstractServer / ServerSetting / Request / Response / FilterChain / Body / 背压"]
  COMMON --> IO["L4 · IoTransportProvider / IoBackendResolver"]
  IO --> JDKNIO["JDK_NIO\nJDK Selector\nLinux epoll / macOS kqueue / Windows select"]
  IO --> JKDAIO["JDK_AIO\nWindows IOCP / Linux epoll"]
  IO --> JDKHTTP["JDK_HTTP\ncom.sun.net.httpserver 内部传输"]
  IO --> NETTY["NETTY family\nNetty NIO / epoll / kqueue / io_uring 可用性判定"]
  COMMON --> HTTP["HTTP 共享路径\n请求头 / keep-alive / 流式 body / 响应写回"]
  COMMON --> FRAME["TCP/UDP 帧路径\n连接级缓冲 / 批量读写 / TCP_NODELAY"]
  COMMON --> RELAY["代理中继路径\n双向 socket / CONNECT / 目标解析 / RespPump"]
```

### 当前能力结论

| 层 | 已确认 | 仍需复测 |
|---|---|---|
| 共享请求/响应层 | NIO/AIO 共用请求体、方法、头、keep-alive 契约；JFR 已定位头部字符串与静态过滤器适配成本 | 头部纯字节路径的配对 ABBA |
| HTTP 传输 | NIO/AIO/Netty/Vert.x/JDK 均能真实启动；`plugin.vertx.http.fast-path` 正确性通过但干净窗口判 WORSE，默认关闭 | raw Vert.x vs Vert.x 适配层当前树的低负载配对基线 |
| TCP/UDP 传输 | JdkTcp d4 339K、AioTcp 48K~118K、UDP/UDP-multi 功能与窗口吞吐已留证 | AioTcp 稳定窗口、多协议专用吞吐 |
| 代理层 | AIO HTTP 第二读者已删除并上线 194；响应 `RespPump` 唯一读者 | 194 线上真实业务流量回归 |
| OS 原生传输 | 位于 L4 `IoTransportProvider` 后端选择层；Linux epoll 已实测收益；Windows IOCP/AIO 已接入；UDP `SO_REUSEPORT` 已接入 | TCP `SO_REUSEPORT` 仅 Linux 可做，尚未实测 |

> **性能口径**：绝对 QPS 只能在同一低负载窗口引用；CPU/请求必须按「计量窗口」计算，不能把预热 CPU 除以计量期请求。放宽门禁的 raw/适配层 ABBA 已完成但结果仅作记录：单样本漂移过大，不能判定 raw 更快。
>
> **层级辨析**：`Server` SPI（L1）按 `ServerBuilder.type(...)` 选的是具体服务实现；`IoTransportProvider`（L4）只在支持的实现内部选择底层 I/O provider。IOCP、epoll、kqueue、io_uring 不是 Server SPI，也不属于 L1 服务实现名。JDK_NIO/JDK_AIO/JDK_HTTP 由 JVM 固定后端；NETTY family（含 Vert.x 的 NETTY transport family）才走 Netty provider 选择。

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
