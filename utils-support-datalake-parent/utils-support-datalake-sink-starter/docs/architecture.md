# utils-support-datalake-sink-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 49 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Filter["Filter · 3"]

```

| 层 | 文件数 |
| --- | --- |
| Filter | 3 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_datalake_support_stage["com.chua.datalake.support.stage · 15"]
  P_com_chua_datalake_support_collector["com.chua.datalake.support.collector · 12"]
  P_com_chua_datalake_support_spi["com.chua.datalake.support.spi · 12"]
  P_com_chua_datalake_support_sink["com.chua.datalake.support.sink · 4"]
  P_com_chua_datalake_support_model["com.chua.datalake.support.model · 3"]
  P_com_chua_datalake_support_pipeline["com.chua.datalake.support.pipeline · 2"]
  P_com_chua_datalake_support_engine["com.chua.datalake.support.engine · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.datalake.support.spi.collection.ActiveCollector` | 8 | utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector |
| extensions | `com.chua.datalake.support.spi.collection.RowParser` | 4 | utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.collection.RowParser |
| extensions | `com.chua.datalake.support.spi.sink.DataSink` | 4 | utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink |
| extensions | `com.chua.datalake.support.spi.stage.StageProcessor` | 11 | utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
