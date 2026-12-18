# utils-support-postgresql-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 14 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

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
  P_com_chua_postgresql_support_meta["com.chua.postgresql.support.meta · 7"]
  P_com_chua_postgresql_support_vector["com.chua.postgresql.support.vector · 3"]
  P_com_chua_postgresql_support_engine["com.chua.postgresql.support.engine · 2"]
  P_com_chua_postgresql_support_ddl["com.chua.postgresql.support.ddl · 1"]
  P_com_chua_postgresql_support_flyway["com.chua.postgresql.support.flyway · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.lang.datasource.engine.ddl.DdlProvider` | 1 | utils-support-datasource-parent/utils-support-postgresql-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DdlProvider |
| extensions | `com.chua.common.support.lang.datasource.engine.Engine` | 1 | utils-support-datasource-parent/utils-support-postgresql-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine |
| extensions | `com.chua.common.support.lang.datasource.flyway.ScriptConverter` | 1 | utils-support-datasource-parent/utils-support-postgresql-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter |
| extensions | `com.chua.common.support.lang.datasource.meta.MetaData` | 1 | utils-support-datasource-parent/utils-support-postgresql-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData |
| extensions | `com.chua.common.support.vector.VectorStorageProvider` | 1 | utils-support-datasource-parent/utils-support-postgresql-starter/src/main/resources/META-INF/extensions/com.chua.common.support.vector.VectorStorageProvider |
| extensions | `com.chua.datasource.support.engine.ReactorEngine` | 1 | utils-support-datasource-parent/utils-support-postgresql-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
