# utils-support-chronicle-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 5 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Provider["Provider · 2"]

```

| 层 | 文件数 |
| --- | --- |
| Provider | 2 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_chronicle_support_collector["com.chua.chronicle.support.collector · 1"]
  P_com_chua_chronicle_support_dispatcher["com.chua.chronicle.support.dispatcher · 1"]
  P_com_chua_chronicle_support_kv["com.chua.chronicle.support.kv · 1"]
  P_com_chua_chronicle_support_lock["com.chua.chronicle.support.lock · 1"]
  P_com_chua_chronicle_support_wal["com.chua.chronicle.support.wal · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.concurrent.dispatcher.DispatcherProvider` | 1 | utils-support-middleware-parent/utils-support-chronicle-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider |
| extensions | `com.chua.common.support.lang.datasource.kv.KvEngine` | 1 | utils-support-middleware-parent/utils-support-chronicle-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine |
| extensions | `com.chua.datalake.support.spi.collection.ActiveCollector` | 1 | utils-support-middleware-parent/utils-support-chronicle-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector |
| services | `com.chua.common.support.concurrent.lock.LockProvider` | 1 | utils-support-middleware-parent/utils-support-chronicle-starter/src/main/resources/META-INF/services/com.chua.common.support.concurrent.lock.LockProvider |
| services | `com.chua.common.support.lang.datasource.kv.KvEngine` | 1 | utils-support-middleware-parent/utils-support-chronicle-starter/src/main/resources/META-INF/services/com.chua.common.support.lang.datasource.kv.KvEngine |
| services | `com.chua.common.support.lang.datasource.kv.KvOperations` | 1 | utils-support-middleware-parent/utils-support-chronicle-starter/src/main/resources/META-INF/services/com.chua.common.support.lang.datasource.kv.KvOperations |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
