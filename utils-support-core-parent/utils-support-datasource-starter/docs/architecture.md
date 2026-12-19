# utils-support-datasource-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 162 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Mapper["Mapper · 1"]
  L_Interceptor["Interceptor · 1"]
  L_Provider["Provider · 5"]
  L_Mapper -.-> L_Interceptor
  L_Interceptor -.-> L_Provider
```

| 层 | 文件数 |
| --- | --- |
| Mapper | 1 |
| Interceptor | 1 |
| Provider | 5 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_datasource_support_dialect["com.chua.datasource.support.dialect · 35"]
  P_com_chua_datasource_support_engine["com.chua.datasource.support.engine · 34"]
  P_com_chua_datasource_support_middleware["com.chua.datasource.support.middleware · 23"]
  P_com_chua_datasource_support_meta["com.chua.datasource.support.meta · 11"]
  P_com_chua_datasource_support_csv["com.chua.datasource.support.csv · 9"]
  P_com_chua_datasource_support_document["com.chua.datasource.support.document · 8"]
  P_com_chua_datasource_support_wrapper["com.chua.datasource.support.wrapper · 8"]
  P_com_chua_datasource_support_datasource["com.chua.datasource.support.datasource · 4"]
  P_com_chua_datasource_support_flyway["com.chua.datasource.support.flyway · 3"]
  P_com_chua_datasource_support_kv["com.chua.datasource.support.kv · 3"]
  P_com_chua_datasource_support_user["com.chua.datasource.support.user · 3"]
  P_com_chua_datasource_support_cluster["com.chua.datasource.support.cluster · 2"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.lang.datasource.dialect.Dialect` | 33 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.dialect.Dialect |
| extensions | `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine` | 2 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.cdc.CdcEngine |
| extensions | `com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher |
| extensions | `com.chua.common.support.lang.datasource.engine.ddl.DdlProvider` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DdlProvider |
| extensions | `com.chua.common.support.lang.datasource.engine.ddl.DslManager` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DslManager |
| extensions | `com.chua.common.support.lang.datasource.engine.Engine` | 2 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine |
| extensions | `com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.interceptor.EngineInterceptor |
| extensions | `com.chua.common.support.lang.datasource.flyway.ScriptConverter` | 2 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter |
| extensions | `com.chua.common.support.lang.datasource.kv.KvEngine` | 2 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine |
| extensions | `com.chua.common.support.lang.datasource.schema.SchemaDriver` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.schema.SchemaDriver |
| extensions | `com.chua.common.support.lang.directory.PolledDirectory` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory |
| extensions | `com.chua.common.support.lang.document.DocumentParser` | 3 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.document.DocumentParser |
| extensions | `com.chua.common.support.lang.document.DocumentTemplate` | 5 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.document.DocumentTemplate |
| extensions | `com.chua.common.support.network.server.transfer.TransferConnector` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.transfer.TransferConnector |
| extensions | `com.chua.common.support.task.idempotent.IdempotentProvider` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.common.support.task.idempotent.IdempotentProvider |
| extensions | `com.chua.datasource.support.cluster.ClusterManager` | 1 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.cluster.ClusterManager |
| extensions | `com.chua.datasource.support.csv.JdbcCsvLoader` | 5 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.csv.JdbcCsvLoader |
| extensions | `com.chua.datasource.support.engine.ReactorEngine` | 3 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine |
| extensions | `com.chua.datasource.support.engine.store.TableStore` | 2 | utils-support-core-parent/utils-support-datasource-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.engine.store.TableStore |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
