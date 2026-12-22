# utils-support-deeplearning-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照；2026-12-22 更新：`KvCacheDecoder` 已迁出至 onnx-starter）：Java 195 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Service["Service · 3"]
  L_Configuration["Configuration · 1"]
  L_Filter["Filter · 1"]
  L_Provider["Provider · 3"]
  L_Client["Client · 10"]
  L_Service -.-> L_Configuration
  L_Configuration -.-> L_Filter
  L_Filter -.-> L_Provider
  L_Provider -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Service | 3 |
| Configuration | 1 |
| Filter | 1 |
| Provider | 3 |
| Client | 10 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_deeplearning_support_image["com.chua.deeplearning.support.image · 29"]
  P_com_chua_deeplearning_support_face["com.chua.deeplearning.support.face · 21"]
  P_com_chua_deeplearning_support_recognition["com.chua.deeplearning.support.recognition · 17"]
  P_com_chua_deeplearning_support_agent["com.chua.deeplearning.support.agent · 16"]
  P_com_chua_deeplearning_support_engine["com.chua.deeplearning.support.engine · 15"]
  P_com_chua_deeplearning_support_audio["com.chua.deeplearning.support.audio · 14"]
  P_com_chua_deeplearning_support_ai["com.chua.deeplearning.support.ai · 13"]
  P_com_chua_deeplearning_support_utils["com.chua.deeplearning.support.utils · 10"]
  P_com_chua_deeplearning_support_ocr["com.chua.deeplearning.support.ocr · 8"]
  P_com_chua_deeplearning_support_model["com.chua.deeplearning.support.model · 7"]
  P_com_chua_deeplearning_support_plate["com.chua.deeplearning.support.plate · 6"]
  P_com_chua_deeplearning_support_translator["com.chua.deeplearning.support.translator · 6"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.ai.agent.Agent` | 4 | utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.agent.Agent |
| extensions | `com.chua.common.support.ai.audio.VirtualClient` | 4 | utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient |
| extensions | `com.chua.deeplearning.support.engine.ModelRegistrar` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
