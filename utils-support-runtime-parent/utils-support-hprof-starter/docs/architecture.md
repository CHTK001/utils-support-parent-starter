# utils-support-hprof-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 19 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Provider["Provider · 1"]

```

| 层 | 文件数 |
| --- | --- |
| Provider | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_hprof_support_converter["com.chua.hprof.support.converter · 3"]
  P_com_chua_hprof_support_model["com.chua.hprof.support.model · 3"]
  P_com_chua_hprof_support_parser["com.chua.hprof.support.parser · 3"]
  P_com_chua_hprof_support_serializer["com.chua.hprof.support.serializer · 3"]
  P_com_chua_hprof_support_action["com.chua.hprof.support.action · 1"]
  P_com_chua_hprof_support_ai["com.chua.hprof.support.ai · 1"]
  P_com_chua_hprof_support_analyzer["com.chua.hprof.support.analyzer · 1"]
  P_com_chua_hprof_support_crash["com.chua.hprof.support.crash · 1"]
  P_com_chua_hprof_support_differ["com.chua.hprof.support.differ · 1"]
  P_com_chua_hprof_support["com.chua.hprof.support · 1"]
  P_com_chua_hprof_support_mcp["com.chua.hprof.support.mcp · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.file.converter.FileConvertSystem` | 3 | utils-support-runtime-parent/utils-support-hprof-starter/src/main/resources/META-INF/extensions/com.chua.common.support.file.converter.FileConvertSystem |
| services | `com.chua.common.support.ai.mcp.McpProvider` | 1 | utils-support-runtime-parent/utils-support-hprof-starter/src/main/resources/META-INF/services/com.chua.common.support.ai.mcp.McpProvider |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
