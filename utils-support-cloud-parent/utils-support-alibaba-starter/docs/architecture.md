# utils-support-alibaba-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 5 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Provider["Provider · 1"]
  L_Client["Client · 2"]
  L_Provider -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Provider | 1 |
| Client | 2 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_alibaba_support["com.chua.alibaba.support · 1"]
  P_com_chua_alibaba_support_cas["com.chua.alibaba.support.cas · 1"]
  P_com_chua_alibaba_support_image["com.chua.alibaba.support.image · 1"]
  P_com_chua_alibaba_support_storage["com.chua.alibaba.support.storage · 1"]
  P_com_chua_alibaba_support_voice["com.chua.alibaba.support.voice · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.ai.chat.ChatClient` | 1 | utils-support-cloud-parent/utils-support-alibaba-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.chat.ChatClient |
| extensions | `com.chua.common.support.ai.image.ImageClient` | 1 | utils-support-cloud-parent/utils-support-alibaba-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.image.ImageClient |
| extensions | `com.chua.common.support.network.ssl.AcmeProvider` | 1 | utils-support-cloud-parent/utils-support-alibaba-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.ssl.AcmeProvider |
| extensions | `com.chua.common.support.network.voice.VoiceCall` | 1 | utils-support-cloud-parent/utils-support-alibaba-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.voice.VoiceCall |
| extensions | `com.chua.common.support.storage.FileStorage` | 1 | utils-support-cloud-parent/utils-support-alibaba-starter/src/main/resources/META-INF/extensions/com.chua.common.support.storage.FileStorage |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
