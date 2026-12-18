# utils-support-asynctask-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 45 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Filter["Filter · 1"]
  L_Client["Client · 4"]
  L_Filter -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Filter | 1 |
| Client | 4 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_asynctask_runtime["com.chua.asynctask.runtime · 11"]
  P_com_chua_asynctask_dispatch["com.chua.asynctask.dispatch · 8"]
  P_com_chua_asynctask["com.chua.asynctask · 7"]
  P_com_chua_asynctask_exception["com.chua.asynctask.exception · 5"]
  P_com_chua_asynctask_spi["com.chua.asynctask.spi · 5"]
  P_com_chua_asynctask_event["com.chua.asynctask.event · 3"]
  P_com_chua_asynctask_store["com.chua.asynctask.store · 3"]
  P_com_chua_asynctask_annotation["com.chua.asynctask.annotation · 1"]
  P_com_chua_asynctask_pipeline["com.chua.asynctask.pipeline · 1"]
  P_com_chua_asynctask_script["com.chua.asynctask.script · 1"]
```

## 3. 入口与使用流程


## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
