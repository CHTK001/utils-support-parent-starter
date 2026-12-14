模块：utils-support-valkey-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-valkey-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Valkey 引擎（Redis 协议同源薄子类，SPI `valkey`），复用 `RediSearchEngine`/`RedisClient` 全部能力，只换 SPI 名，不另写命令实现（`pom.xml` description）。
- 依赖方向：上游 `utils-support-redis-starter`（compile）、`utils-support-datasource-starter`（provided，仅 `@TableName`）；下游：经 `Engine.create("valkey")` / `ServiceProvider.of(KvEngine.class).getExtension("valkey")` 取用。
- 边界：归属本模块仅两个薄子类与其 SPI 索引；不归属 Redis 命令语义、连接池与响应式实现（复用 redis-starter，规则.md R4）；分表/分片不支持（继承默认拒绝）。
- 装配入口：无 Spring 装配（纯 Java utils 层）；SPI 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 与 `...kv.KvEngine` 各 1 行 `valkey=...`。
- 协作契约（与相邻模块）：同步走 Jedis（`RedisReactorEngine`）、响应式走 Lettuce（`reactiveGet/reactivePut` 等），经同一连接配置（`ValkeyClient` javadoc）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Engine SPI 注册（`valkey`） | 支持 | `ValkeyEngine extends RediSearchEngine` + 索引登记；`ValkeyPortalTest.spiResolvesValkeyEngineAndKv` |
| KvEngine SPI 注册（`valkey`） | 支持 | `ValkeyClient extends RedisClient` + 索引登记；同上门户测试 |
| 同步 KV 读写（put/get/containsKey/incr/TTL/前缀扫描/删除） | 未实测 | `ValkeyRealProbeTest.kvEngineSyncRoundTrip`（系统属性 `engine.probe.valkey.url` 门控，无服务端跳过；本轮未启真实 Valkey） |
| Lettuce 响应式读写（reactiveSet/reactiveGet） | 未实测 | `ValkeyRealProbeTest.reactiveRoundTrip`（同门控，本轮未跑） |
| Engine store/query/count（hash 写入 + 扫描回退） | 未实测 | `ValkeyRealProbeTest.engineStoreQueryCount`（同门控，本轮未跑） |
| 分表/分片（sharding） | 不支持 | `ValkeyPortalTest.engineDeclaresNoSharding`：`supportsSharding()=false` 且注册规则抛 `UnsupportedOperationException` |
| HTTP 端点 / Spring 自动装配 | 不支持 | 纯 Java utils 模块：无 `@RestController`、无 `AutoConfiguration.imports`（源码扫描 0 命中） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | VALKEY | com.chua.valkey.support.engine.ValkeyEngine | utils-support-valkey-starter | 支持 | 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` + `@Spi("valkey")`；门户测试断言类名 |
| com.chua.common.support.lang.datasource.kv.KvEngine | VALKEY | com.chua.valkey.support.client.ValkeyClient | utils-support-valkey-starter | 支持 | 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine` + `@Spi("valkey")`；门户测试断言类名 |
| com.chua.redis.support.engine.RediSearchEngine（能力来源） | - | -（继承复用） | utils-support-redis-starter | 未实测 | `ValkeyEngine` 整类继承 store/query/count 与扫描回退（类 javadoc）；真实读写见 §2 门控探针 |

## 4. 任务：已完成

- ~~模块说明/功能矩阵/SPI 矩阵扫描填充~~（2026-12-14，证据：源码 `ValkeyEngine`/`ValkeyClient` javadoc、两份 SPI 索引、`ValkeyPortalTest`/`ValkeyRealProbeTest`；`ops/gen-module-docs.ps1 -Verify`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实链路读写待复验（原因：门控探针 `ValkeyRealProbeTest` 需 `engine.probe.valkey.url` 指向真实 Valkey；前置：起 200.200 Docker valkey 容器后带属性跑测试）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`ValkeyEngine`（`Engine.create("valkey")`）、`ValkeyClient`（`ServiceProvider.of(KvEngine.class).getExtension("valkey")`，构造只建连接池配置、懒连接）。
- 当前有效口径：Valkey 与 Redis RESP/命令集同源；连接串协议名可为 `redis://`，如 `valkey://127.0.0.1:6381`（`ValkeyClient(String)` javadoc）。
- 易踩坑：给 Valkey 另写命令实现即第二份实现（R4/S0）；门户测试只断注册与构造，真实读写必须带系统属性跑探针，无属性跳过不等于通过。
- 最近一次大任务结论：2026-12-14 文档扫描填充（本文件 §1–§3 按源码/索引/测试填充，状态区分支持/不支持/未实测）。
