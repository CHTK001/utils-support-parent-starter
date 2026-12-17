模块：utils-support-travel-redis-starter｜仓库：utils-support-parent-starter｜路径：utils-support-travel-parent/utils-support-travel-redis-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

时间回溯的 **Redis 存储实现**（`TimeRawEngine` 的 `redis` 别名）：ZSET 存记录、自建分片键、行级过期与空分片回收。

- **依赖方向**：`utils-support-travel-starter`（门户/模型/编解码）+ Jedis（版本由根 POM 单源管理）；不依赖 Spring 或业务模块。
- **边界**：只做存储；捕获、装配、治理分别归 `travel-cdc`、`spring-support-travel-starter` 与业务侧。
- **装配入口**：`META-INF/extensions/com.chua.travel.spi.TimeRawEngine`（`redis=...`）；有连接参数，取用 `getNewExtension("redis")` 后 `withUrl(...)`/`withPool(...)` 接线。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 追加（INCR 取号 + ZADD 分片） | 支持 | `RedisTimeRawEngine#append`；`mvn -o -q install -f` EXIT=0 |
| 分片（DAY/MONTH/HOUR/NUMBER，自建键名 + 登记集合） | 支持 | `shardOf` + `travel:event:__shards`；`supportsSharding=true` |
| 按位点/时间窗/行回溯 | 支持 | `read/count/get` 经 `TimeRawMatcher` 过滤；运行期未实测 |
| 行级过期与策略清理（过期/保留天数/最大条数） | 支持 | `collectCleanable` + `purge`（ZREM + 空片摘登记） |
| 分片盘点 | 支持 | `shardStats`（ZCARD + 扫描成员取跨度） |
| 真实 Redis 链路验收 | 未实测 | 需起 Redis 实例断言追加/回溯/清理 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.travel.spi.TimeRawEngine` | `redis` | `RedisTimeRawEngine` | 本模块 | 支持 | 索引 `META-INF/extensions/com.chua.travel.spi.TimeRawEngine` |

## 4. 任务：已完成

- ~~Redis 时间回溯实现（自建分片 + 行级过期）~~（2026-12-17，证据：`mvn -o -q install -f utils-support-travel-parent/utils-support-travel-redis-starter/pom.xml` EXIT=0）

## 5. 任务：进行中

- 真实 Redis 验收（2026-12-17 开始）：起实例断言追加 → 按表回溯 → 行版本 → 策略清理。

## 6. 任务：未完成

- `purge` 的 `limit` 在分片粒度内近似（逐分片 ZREM），非精确上限。
- 关键字/时间窗查询在候选分片上全量扫描后内存过滤，百万级应先按位点窗收窄。

## 7. 上下文说明（大任务后必更新）

- 键：分片 `travel_event_<后缀>`、登记 `travel:event:__shards`、序号 `travel:seq`。
- 记录 JSON 由 `TimeRawCodec` 编解码；`changed` 读回为 `{column,before,after}` map（只按列名判变更）。
- 连接池：`withUrl` 自建（`close()` 时关闭），`withPool` 不接管宿主池生命周期。
- 全局规则 §10：SPI 只指 `ServiceProvider`，索引在 `META-INF/extensions`。
