# utils-support-filestorage-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 62 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Service["Service · 1"]
  L_Filter["Filter · 4"]
  L_Provider["Provider · 38"]
  L_Service -.-> L_Filter
  L_Filter -.-> L_Provider
```

| 层 | 文件数 |
| --- | --- |
| Service | 1 |
| Filter | 4 |
| Provider | 38 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_filestorage_support_preview["com.chua.filestorage.support.preview · 41"]
  P_com_chua_filestorage_support_storage["com.chua.filestorage.support.storage · 7"]
  P_com_chua_filestorage_support_spi["com.chua.filestorage.support.spi · 4"]
  P_com_chua_filestorage_support_filter["com.chua.filestorage.support.filter · 3"]
  P_com_chua_filestorage_support_setting["com.chua.filestorage.support.setting · 3"]
  P_com_chua_filestorage_support_cache["com.chua.filestorage.support.cache · 1"]
  P_com_chua_filestorage_support_flash["com.chua.filestorage.support.flash · 1"]
  P_com_chua_filestorage_support_operation["com.chua.filestorage.support.operation · 1"]
  P_com_chua_filestorage_support_utils["com.chua.filestorage.support.utils · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.network.server.filter.ServerFilter` | 1 | utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter |
| extensions | `com.chua.common.support.storage.FileStorage` | 1 | utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/resources/META-INF/extensions/com.chua.common.support.storage.FileStorage |
| extensions | `com.chua.filestorage.support.preview.FileStoragePreviewProvider` | 37 | utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/resources/META-INF/extensions/com.chua.filestorage.support.preview.FileStoragePreviewProvider |
| extensions | `com.chua.filestorage.support.spi.FileStorageFileSetting` | 1 | utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/resources/META-INF/extensions/com.chua.filestorage.support.spi.FileStorageFileSetting |
| extensions | `com.chua.filestorage.support.spi.FileStorageFilterSetting` | 1 | utils-support-filesystem-parent/utils-support-filestorage-starter/src/main/resources/META-INF/extensions/com.chua.filestorage.support.spi.FileStorageFilterSetting |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
