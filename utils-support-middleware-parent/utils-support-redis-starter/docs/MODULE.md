模块：utils-support-redis-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-redis-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：utils-support-redis-starter 模块（utils-support-parent-starter/utils-support-middleware-parent/utils-support-redis-starter，pom 构建）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 `META-INF/extensions` 提供 Redis/RediSearch 能力实现与运维门户
- 协作契约：提供 SPI：com.chua.common.support.concurrent.dispatcher.DispatcherProvider、com.chua.common.support.concurrent.rate.RateLimiterProvider、com.chua.common.support.config.center.ConfigCenter、com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.meta.SearchEngine、com.chua.common.support.lang.datasource.series.SeriesEngine、com.chua.common.support.network.discovery.AbstractServiceDiscovery、com.chua.common.support.network.discovery.ServiceDiscovery 等 12 项；消费 SPI：com.chua.common.support.lang.datasource.kv.KvEngine、com.chua.redis.support.command.RedisCommandHandler
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Redis 键空间 CDC | 支持（best-effort；非行级 CDC、无位点续读） | `RedisCdcEngine` 使用 keyevent Pub/Sub；DB 从 URI 路径选择；`RedisCdcPortalTest` 锁住非空位点拒绝与事件类别探测。SET 不携带键原值存在性，操作映射是近似语义；多结构事件回查当前值而非变更前后快照 |
| Redis Streams 持久化事件源 | 支持（Valkey 8 真实链路已测） | `RedisStreamChangeSource`：XREAD stream ID 位点、XREADGROUP+XACK、失败后 pending 保留与 XAUTOCLAIM 重领、无 seed 最早起读、裁剪后的位点续读；真实 Valkey 8（Redis 协议兼容）`RedisStreamChangePortalTest` 5/5，0 skipped |
| SPI 实现组 com.chua.common.support.concurrent.dispatcher.DispatcherProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.concurrent.rate.RateLimiterProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.concurrent.rate.RateLimiterProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.config.center.ConfigCenter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.SearchEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.series.SeriesEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.AbstractServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.ServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.sink.DataSink（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.ReactorEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.redis.support.command.RedisCommandHandler（6 个实现） | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.stream.change.StreamChangeSource | redis-stream | com.chua.redis.support.stream.RedisStreamChangeSource | utils-support-redis-starter | 支持（Valkey 8 真实链路已测） | SPI 索引；真实 Valkey 8 `RedisStreamChangePortalTest` 5/5，0 skipped；保留长度由服务端策略控制 |
| com.chua.common.support.concurrent.dispatcher.DispatcherProvider | redis | com.chua.redis.support.dispatcher.RedissonDispatcherProvider | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.concurrent.rate.RateLimiterProvider | redis | com.chua.redis.support.rate.RedisRateLimiterProvider | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.concurrent.rate.RateLimiterProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.config.center.ConfigCenter | redis | com.chua.redis.support.config.RedisConfigCenter | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | redis | com.chua.redis.support.engine.RediSearchEngine | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | redisearch | com.chua.redis.support.transfer.RediSearchTransferConnector | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector 索引登记；`translatePredicate(BTreeNode)` 供 Engine wrapper 复用；`RediSearchTransferConnectorTest` 14/14，空 IN 恒假、空 NOT IN 恒真；GroupBy 条件保存 `Condition` AST 后统一交门户渲染 |
| com.chua.common.support.lang.datasource.meta.SearchEngine | redis | com.chua.redis.support.meta.RedisSearchEngineImpl | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.series.SeriesEngine | redis | com.chua.redis.support.engine.RedisSeriesEngine | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.AbstractServiceDiscovery | redis | com.chua.redis.support.discovery.RedisServiceDiscovery | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.ServiceDiscovery | redis | com.chua.redis.support.discovery.RedisServiceDiscovery | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | redis-search | com.chua.redis.support.sink.RedisSearchSink | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | redis | com.chua.redis.support.engine.RedisReactorEngine | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | redis | com.chua.redis.support.spi.RedisClientProvider | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |
| com.chua.redis.support.command.RedisCommandHandler | DEL | com.chua.redis.support.command.DelCommandHandler | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引登记；本模块源码含实现类 |
| com.chua.redis.support.command.RedisCommandHandler | EXPIRE | com.chua.redis.support.command.ExpireCommandHandler | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引登记；本模块源码含实现类 |
| com.chua.redis.support.command.RedisCommandHandler | GET | com.chua.redis.support.command.GetCommandHandler | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引登记；本模块源码含实现类 |
| com.chua.redis.support.command.RedisCommandHandler | HSET | com.chua.redis.support.command.HsetCommandHandler | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引登记；本模块源码含实现类 |
| com.chua.redis.support.command.RedisCommandHandler | INCR | com.chua.redis.support.command.IncrCommandHandler | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引登记；本模块源码含实现类 |
| com.chua.redis.support.command.RedisCommandHandler | SET | com.chua.redis.support.command.SetCommandHandler | utils-support-redis-starter | 支持 | META-INF/extensions/com.chua.redis.support.command.RedisCommandHandler 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.kv.KvEngine | - | -（消费） | utils-support-redis-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-middleware-parent/utils-support-redis-starter/src/main/java/com/chua/redis/support/client/RedisClient.java、utils-support-parent-starter/utils-support-middleware-parent/utils-support-redis-starter/src/main/java/com/chua/redis/support/client/RedisClient.java |
| com.chua.redis.support.command.RedisCommandHandler | - | -（消费） | utils-support-redis-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-middleware-parent/utils-support-redis-starter/src/main/java/com/chua/redis/support/engine/RedisEngine.java |
| com.chua.datasource.support.user.UserManager | redis | com.chua.redis.support.user.RedisUserManager | utils-support-redis-starter | 支持（注册；真实 ACL 未实测） | 2026-12-19：Redis 6+ ACL（`ACL USERS/SETUSER/DELUSER`），连接串经 `getNewExtension("redis", uri)` 传入；`getExtension("redis")` 因缺无参构造返回 null 属设计；`RedisOpsPortalTest` 4/4 |
| com.chua.common.support.lang.datasource.meta.MetaData | redis | com.chua.redis.support.meta.RedisSearchMetaData | utils-support-redis-starter | 支持 | 非独立 SPI 索引：`RediSearchEngine.meta()` 直接返回；`user()` 走 ACL（`RedisMetaUser`）、`index/trigger` 不支持 |
| com.chua.datasource.support.cluster.ClusterManager | redis | com.chua.redis.support.cluster.RedisClusterManager | utils-support-redis-starter | 支持（注册；真实 CLUSTER 未实测） | 2026-12-19：`CLUSTER INFO/NODES` 出拓扑，`CLUSTER FAILOVER [FORCE|TAKEOVER]` 为唯一写动作；`tasks()` 恒空（Redis 无 DDL 队列）；未开集群返回 standalone 拓扑 + 原因 |

## 4. 任务：已完成

- ~~Redis Streams 真实链路验收（plain XREAD 续读、消费组 ACK、失败重领、阻塞关闭）~~（2026-12-22，证据：真实 Valkey 8（192.168.200.200:16379，db15 隔离，Redis 协议兼容）探针 28/28 全过（`temp/redis-stream-probe/probe-result.txt`），覆盖 plain seed 续读/无 seed 最早起读、消费组 XACK 后 PEL 归零、监听器抛异常不确认且 31s idle 后经 XAUTOCLAIM 重领再 ACK、阻塞中 close() 立即返回且 10 连 start/close 无泄漏；模块全量 37 run / 0 fail / 0 error / 4 skipped（`RedisStreamChangePortalTest` 5/5，0 skipped，`-Dstream.probe.redis.url=redis://192.168.200.200:16379/15`）BUILD SUCCESS。验收过程修出两个真实缺陷：未设 seed 时 `XGROUP CREATE`/`XREAD` 用 `StreamEntryID.MINIMUM_ID`（线上序列化为 `-`）被服务端拒绝，改为显式 `0-0`（`EARLIEST_ID`）；并修正并发会话遗留测试的 Jedis 8.0.2 API 误用（`getCount()`→`getTotal()`）与位点断言竞态）
- ~~把 ACL 用户能力接到统一元数据门户 `engine.meta().user()`（一次覆盖 redis + valkey）~~（2026-12-21，证据：新增 `RedisMetaUser`（`MetaUser` 实现，复用引擎 `JedisPool` 而非另开连接）+ `RedisSearchMetaData.user()/supportsUser()` 接线；`ValkeyEngine extends RediSearchEngine` 自动继承，SPI 探针按 `redis`/`valkey` 两名解析均得 `RedisSearchMetaData`/`RedisMetaUser`（10/10）。`RedisMetaUserPortalTest` 3/3；真实 ACL 生命周期在 Redis 7 与 Valkey 8 一次性容器上各 3/3、Skipped=0；模块全量 28 例（skip 3 为既有真实库探针）BUILD SUCCESS）

- ~~补 Redis 的用户（ACL）与集群两个运维能力~~（2026-12-19，证据：`RedisUri` 统一连接串解析 + `RedisUserManager` + `RedisClusterManager` + 两个 SPI 索引；`mvn -o test -Dtest=RedisOpsPortalTest` 4/4；真实 Redis 服务端的 ACL/CLUSTER 命令链路未实测）

- ~~明确 Redis CDC 不支持续读且修正 keyevent 能力探测~~（2026-12-21，证据：非空 fromPosition fail-fast、position 恒 null；DB 按 URI；完整事件类别探测、删除/写入近似映射；`RedisCdcPortalTest` 3/3）
- ~~Redis CDC 按连接串订阅目标 DB 并回查集合类型值~~（2026-12-21，证据：频道按 `RedisUri.database()` 构造；hash/list/set/zset 回查对应结构；写入事件仅作为 keyspace mutation 近似映射，不声称 INSERT/UPDATE 精确语义）

- ~~SQL ↔ RediSearch 转换器（FT.SEARCH / HSET / DEL，双向）与 `RediSearchQueryConverter` 收口~~（2026-12-18，证据：`RediSearchTransferConnectorTest` 14/14；`RediSearchQueryConverter` 通过门户解析 SQL WHERE 与顺序参数，删除其手写语法）
- ~~聚合投影：COUNT/SUM/AVG/MIN/MAX → FT.AGGREGATE 的 GROUPBY + REDUCE，聚合别名排序 → SORTBY @别名；无 HAVING~~（2026-12-18，证据：`countGroupByRendersAggregateAndRoundTrips`/`aggregateMetricsRenderReduceAndRoundTrips`/`aggregateHavingIsRejected`）
- ~~RediSearch GroupBy 条件 AST 化：链式条件保存 `Condition`，执行前经 `SqlConditions` + `SqlTransferConnector.translatePredicate` 生成 FT.AGGREGATE 过滤片段；空 IN 恒假、空 NOT IN 恒真~~（2026-12-21，证据：Redis 全量 `34 run / 0 failure / 0 error / 4 skipped`；clean 后 `RediSearchTransferConnectorTest` 14/14）

- ~~RedisClient 补 KvEngine CAS（Lua 经结构化 evalScript）及真实链路验证~~（2026-12-15，证据：`evalScript` 走 Lettuce `conn.eval` 结构化调用不经空格切分，与 spring 侧 `RedisKvEngine` 同脚本；`RedisClientCasTest` 2/2 真跑过（200.200 Docker redis:7-alpine 16380，系统属性 `kit.redis.url` 门控，Tests run: 2 全过，BUILD SUCCESS，日志 `temp/kv-round3-probe/redis-run.log`；探针容器已删回 0 残留）；2026-12-24 删除仅 SPI assertNotNull 的 `spiResolvesRedisClient` 后保留 1 个 `kit.redis.url` 门控 CAS 用例（无属性 `1 run / 1 skipped`）；顺带补模块 pom 的 junit-jupiter(test) 声明——此前本模块测试类靠残留 classpath 编译、整模块 testCompile 实际缺 JUnit）
- 弱断言清理（2026-12-24）：`RedisClientCasTest#spiResolvesRedisClient`（仅 SPI `getExtension("redis")` assertNotNull）已删除；文件保留 `kit.redis.url` 门控的 `compareAndSetSemantics`，无属性环境 `Tests run: 1, Skipped: 1`，BUILD SUCCESS。
- ~~修 `RedisCommandHandlerTest` 无 Redis 时误报 ERROR~~（2026-12-15，证据：Jedis 构造即建连，原实现把 `new Jedis(...)` 放在 try 之外，连接失败在 assumption 之前抛出→整模块红（8 run / 2 errors）；改为构造也在保护内 + `TestAbortedException` 直通、失败时 closeQuietly。无 Redis：8 run / 0 fail / 0 error / 3 skipped BUILD SUCCESS；带 200.200 Docker redis:7-alpine（16380）真实例：8 run / 0 fail / 0 error / 0 skipped BUILD SUCCESS；探针容器已删）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中



## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- Redis 运维口径（2026-12-19）：用户与集群都没有 `DataSource`，靠 `RedisUri`（`redis://[user:pass@]host:port/db`）作构造参数，宿主必须用 `getNewExtension("redis", uri)` 取实例；`type()` 只报 `redis`，Valkey 由子类改成 `valkey`。ACL 语义映射：口令= `>口令`、授权= 原样 ACL 规则（`~app:*` / `+@read`）、回收= `-规则`，`withHost` 无意义只记 debug；Redis 5 及以前没有 ACL，命令报 `unknown command` 时已翻译成「需要 Redis 6+」。集群：`CLUSTER INFO` 判 `cluster_enabled`，未开集群返回 standalone 拓扑 + 原因；唯一写动作 `failover`（参数只接受 FORCE/TAKEOVER/空，非法值在任何建连之前就拒绝）。
- Redis CDC 的限制（2026-12-21）：keyspace notifications 是 Pub/Sub 尽力实时广播，没有历史队列/续读游标；`position()` 必须是 null，非空 `fromPosition` 明确拒绝，不伪造 channel/key 字符串当 checkpoint。按 URI 订阅一个逻辑库；回查拿到的是事件发生时的当前值，不是 before/after 快照，快速连续写可能合并到相同当前态；SET 也无法判定该 key 是首次创建还是覆盖，所以 CdcEvent 的 INSERT/UPDATE 分类只是近似。需要可靠行级变更和停机续读时使用 Debezium/MySQL CDC 等日志型实现。
- Redis Streams 事件源边界（2026-12-22）：无消费组时使用 XREAD 与 stream ID；有 group 时按组起点建组，XREADGROUP 新消息成功回调后 XACK，超时未确认消息通过 XAUTOCLAIM 在至少 30 秒后重领。异常回调不 ACK，至少一次投递可能重复。关闭会关闭阻塞连接。真实 Valkey 8 服务测试验证这些语义、0-0 默认起点与裁剪后位点续读（5/5）。流的保留由 MAXLEN/过期策略决定；被裁剪掉的历史无法由消费者恢复。启动前 `seedPosition` 只接受 `<毫秒>-<序号>`；`currentPosition` 只代表本实例已成功处理/确认的消息。
- **Jedis 8 的 `StreamEntryID.MINIMUM_ID` 不能当 0-0 下发（2026-12-22 真实缺陷）**：`toString()` 是 `-`，直接用于 `XGROUP CREATE` / `XREAD` 会被服务端以 `ERR Invalid stream ID specified as stream command argument` 拒绝——消费组与 plain 模式在「未设 seed」时双双起不来。修法 = 常量 `EARLIEST_ID = new StreamEntryID("0-0")`；`XAUTOCLAIM` 的游标参数传 `MINIMUM_ID` 是合法的（服务端会归一），只有建组/读游标不能传。另：`StreamPendingSummary` 的 API 是 `getTotal()`，没有 `getCount()`；`currentPosition` 在监听器回调后才更新，断言必须轮询等待而不是回调即比。

- **两套 ACL 契约并存，不要混用（2026-12-21）**：`com.chua.datasource.support.user.UserManager`（步骤式，`CreateUserStep` + `UserInfo`，SPI 名 `redis`，靠 `getNewExtension("redis", uri)` 取）与 `com.chua.common.support.lang.datasource.meta.MetaUser`（链式 builder + `UserDef`，经 `engine.meta().user()` 取）描述同一批 Redis ACL 用户，但签名不兼容，谁也不能替谁。**门户侧用 `MetaUser`**；`MetaUser` 实现**复用引擎已建的 `JedisPool`**（`Supplier<JedisPool>` 延迟取用，因 `meta()` 可能早于数据源注册），**不要**自己解析 URI 另开连接池——`RedisEngine` 根本不保留连接串（`SimpleRedisDataSource#url()` 恒 null），另开会变成「引擎连 A、用户管理连 B」。语义差异：`MetaUser.list()` 的 `UserDef.host` 留空（Redis 用户不绑来源主机，填连接地址会被误读成限制项）；`alter().withPassword(...)` 是**追加**（`ACL SETUSER >pass` 不清旧口令，`resetpass` 属破坏性操作不隐式做）；`drop()` 对不存在的用户返回 false 而非抛异常。

- 关键类/入口：RedisConfigCenter、RediSearchEngine、RedisRateLimiterProvider、RedisSearchEngineImpl、RedisSeriesEngine、RedissonDispatcherProvider、RedisSearchMetaData（`engine.meta()`）、RedisMetaUser（`meta().user()`）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑（2026-12-21 补）：① `RedisMetaUser.requireUsername` 必须用 `StringUtils.isBlank` 而非 `isEmpty`——`"  "` 不是空串，发到 `ACL SETUSER` 会建出带前导空格的用户，之后在 `ACL USERS` 里按常规输入匹配不到（静默错误）；② 口令侧**仍用 `isEmpty`** 是对的——RESP 数组逐项传参，带空格的口令合法，只有空串才表示「不设口令」，换成 `isBlank` 会把合法口令误判为空；③ `ValkeyEngine` 没有任何 `MetaData` 相关代码，`meta().user()` 完全来自 `RediSearchEngine.meta()` 的继承——**判断「valkey 有没有这个能力」不要 grep valkey 模块**，要按 SPI 名跑一遍解析（`temp/engine-p1/run-redis-probe.ps1`）。
- RediSearch 条件渲染（2026-12-21）：GroupBy wrapper 保存 `Condition` AST，执行时经 `SqlConditions.toTree` 与 `SqlTransferConnector.translatePredicate` 转成 FT.AGGREGATE 的 `FILTER` 语法；空 `IN` 用「字段存在 AND 字段不存在」表达恒假，避免简单负匹配把缺字段文档算进结果；空 `NOT IN` 表达全匹配。谓词渲染留在 `RediSearchTransferConnector`，Engine 不复制 escape/范围/LIKE 语法。
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-22 Redis Streams 真实链路验收完成——Valkey 8 真实服务端 28/28 探针 + 模块全量 37 run / 0 fail / 0 error / 4 skipped（`RedisStreamChangePortalTest` 5/5 含 XAUTOCLAIM 重领、无 seed 起读、裁剪后续读）；修出 `MINIMUM_ID` 序列化为 `-` 的真实缺陷并改为显式 `0-0`。此前 2026-12-21 RediSearchEngine GroupBy 条件统一保存 Condition AST 并由转换门户渲染；空 IN/NOT IN 分别保持恒假/恒真；RedisSearch 服务端仍未起（谓词渲染仅有转换器级测试）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
