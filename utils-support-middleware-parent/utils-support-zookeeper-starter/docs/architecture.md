# utils-support-zookeeper-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 6 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Provider["Provider · 1"]
  L_Client["Client · 1"]
  L_Provider -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Provider | 1 |
| Client | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_zookeeper_support_client["com.chua.zookeeper.support.client · 1"]
  P_com_chua_zookeeper_support_config["com.chua.zookeeper.support.config · 1"]
  P_com_chua_zookeeper_support_discovery["com.chua.zookeeper.support.discovery · 1"]
  P_com_chua_zookeeper_support_kv["com.chua.zookeeper.support.kv · 1"]
  P_com_chua_zookeeper_support_manage["com.chua.zookeeper.support.manage · 1"]
  P_com_chua_zookeeper_support_spi["com.chua.zookeeper.support.spi · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.config.center.ConfigCenter` | 1 | utils-support-middleware-parent/utils-support-zookeeper-starter/src/main/resources/META-INF/extensions/com.chua.common.support.config.center.ConfigCenter |
| extensions | `com.chua.common.support.lang.datasource.kv.KvEngine` | 1 | utils-support-middleware-parent/utils-support-zookeeper-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine |
| extensions | `com.chua.common.support.network.discovery.AbstractServiceDiscovery` | 1 | utils-support-middleware-parent/utils-support-zookeeper-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery |
| extensions | `com.chua.common.support.network.discovery.ServiceDiscovery` | 1 | utils-support-middleware-parent/utils-support-zookeeper-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery |
| extensions | `com.chua.datasource.support.middleware.MiddlewareClientProvider` | 1 | utils-support-middleware-parent/utils-support-zookeeper-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider |
| extensions | `com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider` | 1 | utils-support-middleware-parent/utils-support-zookeeper-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
