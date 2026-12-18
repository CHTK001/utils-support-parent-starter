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

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
