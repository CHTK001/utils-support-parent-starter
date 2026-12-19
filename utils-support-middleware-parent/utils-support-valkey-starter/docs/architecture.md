# utils-support-valkey-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 5 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Client["Client · 1"]

```

| 层 | 文件数 |
| --- | --- |
| Client | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_valkey_support_engine["com.chua.valkey.support.engine · 2"]
  P_com_chua_valkey_support_client["com.chua.valkey.support.client · 1"]
  P_com_chua_valkey_support_cluster["com.chua.valkey.support.cluster · 1"]
  P_com_chua_valkey_support_user["com.chua.valkey.support.user · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine` | 1 | utils-support-middleware-parent/utils-support-valkey-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.cdc.CdcEngine |
| extensions | `com.chua.common.support.lang.datasource.engine.Engine` | 1 | utils-support-middleware-parent/utils-support-valkey-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine |
| extensions | `com.chua.common.support.lang.datasource.kv.KvEngine` | 1 | utils-support-middleware-parent/utils-support-valkey-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine |
| extensions | `com.chua.datasource.support.cluster.ClusterManager` | 1 | utils-support-middleware-parent/utils-support-valkey-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.cluster.ClusterManager |
| extensions | `com.chua.datasource.support.user.UserManager` | 1 | utils-support-middleware-parent/utils-support-valkey-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.user.UserManager |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
