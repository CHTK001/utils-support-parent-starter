# utils-support-redis-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 42 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Provider["Provider · 4"]
  L_Client["Client · 1"]
  L_Provider -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Provider | 4 |
| Client | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_redis_support_engine["com.chua.redis.support.engine · 9"]
  P_com_chua_redis_support_command["com.chua.redis.support.command · 7"]
  P_com_chua_redis_support_model["com.chua.redis.support.model · 7"]
  P_com_chua_redis_support_meta["com.chua.redis.support.meta · 3"]
  P_com_chua_redis_support_client["com.chua.redis.support.client · 2"]
  P_com_chua_redis_support_server["com.chua.redis.support.server · 2"]
  P_com_chua_redis_support_cluster["com.chua.redis.support.cluster · 1"]
  P_com_chua_redis_support_config["com.chua.redis.support.config · 1"]
  P_com_chua_redis_support_datasource["com.chua.redis.support.datasource · 1"]
  P_com_chua_redis_support_deduplicate["com.chua.redis.support.deduplicate · 1"]
  P_com_chua_redis_support_discovery["com.chua.redis.support.discovery · 1"]
  P_com_chua_redis_support_dispatcher["com.chua.redis.support.dispatcher · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.concurrent.dispatcher.DispatcherProvider` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider |
| extensions | `com.chua.common.support.concurrent.rate.RateLimiterProvider` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.rate.RateLimiterProvider |
| extensions | `com.chua.common.support.config.center.ConfigCenter` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.config.center.ConfigCenter |
| extensions | `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.cdc.CdcEngine |
| extensions | `com.chua.common.support.lang.datasource.engine.Engine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine |
| extensions | `com.chua.common.support.lang.datasource.kv.KvEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine |
| extensions | `com.chua.common.support.lang.datasource.meta.SearchEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine |
| extensions | `com.chua.common.support.lang.datasource.series.SeriesEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine |
| extensions | `com.chua.common.support.lang.datasource.transfer.SqlTransferConnector` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector |
| extensions | `com.chua.common.support.network.discovery.AbstractServiceDiscovery` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery |
| extensions | `com.chua.common.support.network.discovery.ServiceDiscovery` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery |
| extensions | `com.chua.datalake.support.spi.sink.DataSink` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink |
| extensions | `com.chua.datasource.support.cluster.ClusterManager` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.cluster.ClusterManager |
| extensions | `com.chua.datasource.support.engine.ReactorEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine |
| extensions | `com.chua.datasource.support.middleware.MiddlewareClientProvider` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider |
| extensions | `com.chua.datasource.support.user.UserManager` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.datasource.support.user.UserManager |
| extensions | `com.chua.redis.support.command.RedisCommandHandler` | 6 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler |
| extensions | `com.chua.travel.spi.TimeRawEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/extensions/com.chua.travel.spi.TimeRawEngine |
| services | `com.chua.common.support.concurrent.lock.LockProvider` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/services/com.chua.common.support.concurrent.lock.LockProvider |
| services | `com.chua.common.support.lang.datasource.kv.KvEngine` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/services/com.chua.common.support.lang.datasource.kv.KvEngine |
| services | `com.chua.common.support.lang.datasource.kv.KvOperations` | 1 | utils-support-middleware-parent/utils-support-redis-starter/src/main/resources/META-INF/services/com.chua.common.support.lang.datasource.kv.KvOperations |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
