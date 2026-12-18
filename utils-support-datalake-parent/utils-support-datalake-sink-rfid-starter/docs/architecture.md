# utils-support-datalake-sink-rfid-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 21 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Client["Client · 3"]

```

| 层 | 文件数 |
| --- | --- |
| Client | 3 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_rfid_support["com.chua.rfid.support · 8"]
  P_com_chua_rfid_support_model["com.chua.rfid.support.model · 5"]
  P_com_chua_rfid_support_client["com.chua.rfid.support.client · 3"]
  P_com_chua_rfid_support_collector["com.chua.rfid.support.collector · 2"]
  P_com_chua_rfid_support_parser["com.chua.rfid.support.parser · 2"]
  P_com_chua_rfid_support_codec["com.chua.rfid.support.codec · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.datalake.support.spi.collection.ActiveCollector` | 2 | utils-support-datalake-parent/utils-support-datalake-sink-rfid-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector |
| extensions | `com.chua.rfid.support.MethaneParser` | 4 | utils-support-datalake-parent/utils-support-datalake-sink-rfid-starter/src/main/resources/META-INF/extensions/com.chua.rfid.support.MethaneParser |
| extensions | `com.chua.rfid.support.RfidCodec` | 2 | utils-support-datalake-parent/utils-support-datalake-sink-rfid-starter/src/main/resources/META-INF/extensions/com.chua.rfid.support.RfidCodec |
| extensions | `com.chua.rfid.support.RfidReader` | 5 | utils-support-datalake-parent/utils-support-datalake-sink-rfid-starter/src/main/resources/META-INF/extensions/com.chua.rfid.support.RfidReader |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
