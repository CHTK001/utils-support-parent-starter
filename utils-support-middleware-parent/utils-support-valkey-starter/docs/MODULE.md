模块：utils-support-valkey-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-valkey-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：Valkey 引擎（Redis 协议同源薄子类，SPI `valkey`），复用 `RediSearchEngine`/`RedisClient` 全部能力，只换 SPI 名，不另写命令实现（`pom.xml` description）。
- 依赖方向：上游 `utils-support-redis-starter`（compile）、`utils-support-datasource-starter`（provided，仅 `@TableName`）；下游：经 `Engine.create("valkey")` / `ServiceProvider.of(KvEngine.class).getExtension("valkey")` 取用。
- 边界：归属本模块仅两个薄子类与其 SPI 索引；不归属 Redis 命令语义、连接池与响应式实现（复用 redis-starter，规则.md R4）；分表/分片不支持（继承默认拒绝）。
- 装配入口：无 Spring 装配（纯 Java utils 层）；SPI 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 与 `...kv.KvEngine` 各 1 行 `valkey=...`。
- 协作契约（与相邻模块）：同步走 Jedis（`RedisReactorEngine`）、响应式走 Lettuce（`reactiveGet/reactivePut` 等），经同一连接配置（`ValkeyClient` javadoc）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Valkey keyspace CDC | 支持（复用 Redis best-effort；非行级 CDC、无位点续读） | `ValkeyCdcEngine extends RedisCdcEngine`，DB/事件类别/恢复位点语义与 Redis 相同 |
| Valkey Streams 持久化事件源 | 支持（Valkey 8 真实链路已测） | SPI `valkey-stream` 继承 `RedisStreamChangeSource`；Valkey 8 Streams 测试 5/5，SPI 门户 `ValkeyPortalTest` 3/3；保留限制见 Redis 模块文档 |
| Engine SPI 注册（`valkey`） | 支持 | `ValkeyEngine extends RediSearchEngine` + 索引登记；`ValkeyPortalTest.spiResolvesValkeyEngineAndKv` |
| KvEngine SPI 注册（`valkey`） | 支持 | `ValkeyClient extends RedisClient` + 索引登记；同上门户测试 |
| 同步 KV 读写（put/get/containsKey/incr/TTL/前缀扫描/删除） | 支持 | `ValkeyRealProbeTest.kvEngineSyncRoundTrip` 真实跑过（200.200 Docker valkey:8，2026-12-15，证据 `temp/valkey-probe-run.log`） |
| KvEngine CAS 原子比较更新（继承 RedisClient Lua） | 支持 | `ValkeyRealProbeTest.kvEngineCompareAndSet` 真实跑过（200.200 Docker valkey:8 16381，条件创建/更新/删除守卫 + KEEPTTL 保留，2026-12-15，`Tests run: 7` 全过） |
| Lettuce 响应式读写（reactiveSet/reactiveGet） | 支持 | `ValkeyRealProbeTest.reactiveRoundTrip` 同轮真跑（同日志） |
| Engine store/query/count（hash 写入 + 扫描回退） | 支持 | `ValkeyRealProbeTest.engineStoreQueryCount` 同轮真跑（同日志） |
| 分表/分片（sharding） | 不支持 | `ValkeyPortalTest.engineDeclaresNoSharding`：`supportsSharding()=false` 且注册规则抛 `UnsupportedOperationException` |
| HTTP 端点 / Spring 自动装配 | 不支持 | 纯 Java utils 模块：无 `@RestController`、无 `AutoConfiguration.imports`（源码扫描 0 命中） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.cdc.CdcEngine | valkey | com.chua.valkey.support.engine.ValkeyCdcEngine | utils-support-valkey-starter | 支持（继承 Redis best-effort keyevent；无位点续读） | ValkeyCdcEngine extends RedisCdcEngine；Redis 实现限制见 redis-starter MODULE.md §7 |
| com.chua.common.support.stream.change.StreamChangeSource | valkey-stream | com.chua.valkey.support.stream.ValkeyStreamChangeSource | utils-support-valkey-starter | 支持（继承 Redis Streams；真实服务未实测） | SPI 索引；Redis Streams 实现由 Redis starter 提供，Valkey 子类只覆盖 type 与别名 |
| com.chua.common.support.lang.datasource.engine.Engine | VALKEY | com.chua.valkey.support.engine.ValkeyEngine | utils-support-valkey-starter | 支持 | 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` + `@Spi("valkey")`；门户测试断言类名 |
| com.chua.common.support.lang.datasource.kv.KvEngine | VALKEY | com.chua.valkey.support.client.ValkeyClient | utils-support-valkey-starter | 支持 | 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine` + `@Spi("valkey")`；门户测试断言类名 |
| com.chua.redis.support.engine.RediSearchEngine（能力来源） | - | -（继承复用） | utils-support-redis-starter | 支持 | `ValkeyEngine` 整类继承 store/query/count 与扫描回退；真实读写 2026-12-15 经 §2 探针验证（同日志） |
| com.chua.datasource.support.user.UserManager | valkey | com.chua.valkey.support.user.ValkeyUserManager | utils-support-valkey-starter | 支持（注册；真实 ACL 未实测） | 2026-12-19：整类复用 `RedisUserManager`，只换别名与 `type()`；`ValkeyOpsPortalTest` 2/2 |
| com.chua.datasource.support.cluster.ClusterManager | valkey | com.chua.valkey.support.cluster.ValkeyClusterManager | utils-support-valkey-starter | 支持（注册；真实 CLUSTER 未实测） | 2026-12-19：整类复用 `RedisClusterManager`（Valkey 的 CLUSTER 命令同源） |

## 4. 任务：已完成

- ~~弱断言清理：`ValkeyPortalTest.clientConstructorsDoNotThrow` 改写为错误语义断言~~（2026-12-24，证据：`clientRejectsEmptyUrlAndInvalidCasArguments` 断言空连接串构造拒绝与 CAS 非法参数本地拒绝，`ValkeyPortalTest` 3/3 全过，BUILD SUCCESS）
- ~~补 Valkey 的用户（ACL）与集群两个运维能力（复用 Redis 实现，只换别名）~~（2026-12-19，证据：`ValkeyUserManager`/`ValkeyClusterManager` + 两个索引；`ValkeyOpsPortalTest` 2/2；真实 Valkey 未实测）

- ~~README 建设：三 SPI 别名/能力边界/门户与真实链路测试跑法说明~~（2026-12-15，证据：README.md 与 `ValkeyEngine`/`ValkeyClient`/`ValkeyCdcEngine`、三个索引及两份测试逐项核对；编码 BOM=0/FFFD=0）

- ~~模块说明/功能矩阵/SPI 矩阵扫描填充~~（2026-12-14，证据：源码 `ValkeyEngine`/`ValkeyClient` javadoc、两份 SPI 索引、`ValkeyPortalTest`/`ValkeyRealProbeTest`；`ops/gen-module-docs.ps1 -Verify`）
- ~~KvEngine CAS 真实链路（继承 Lua 脚本）~~（2026-12-15，证据：`ValkeyRealProbeTest.kvEngineCompareAndSet` 真跑过（200.200 Docker valkey:8 16381），双类合计 Tests run: 7 全过 BUILD SUCCESS（日志 `temp/kv-round3-probe/valkey-run.log`），探针容器已删）
- ~~真实链路读写复验（200.200 Docker valkey:8）~~（2026-12-15，证据：mvn test 双类 6/6、BUILD SUCCESS，日志 `temp/valkey-probe-run.log`；探针容器 valkey-probe 已停删）

## 5. 任务：进行中



## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- Valkey 运维口径（2026-12-19）：`ValkeyUserManager` / `ValkeyClusterManager` 整类继承 Redis 实现，只覆盖 `type()`，不复制逻辑；索引与构造参数口径与 redis 一致（`getNewExtension("valkey", uri)`）。Valkey 与 Redis 的 ACL/CLUSTER 命令同源，出现差异时在子类覆盖对应方法。

- 关键类/入口：`ValkeyEngine`（`Engine.create("valkey")`）、`ValkeyClient`（`ServiceProvider.of(KvEngine.class).getExtension("valkey")`，构造只建连接池配置、懒连接）。
- 当前有效口径：Valkey 与 Redis RESP/命令集同源；连接串协议名可为 `redis://`，如 `valkey://127.0.0.1:6381`（`ValkeyClient(String)` javadoc）。
- 易踩坑：给 Valkey 另写命令实现即第二份实现（R4/S0）；门户测试断注册与客户端错误语义（空 URL / 非法 CAS 参数拒绝），真实读写必须带系统属性跑探针，无属性跳过不等于通过。
- 最近一次大任务结论：2026-12-15 真实链路复验通过（200.200 Docker valkey:8，mvn 双类 6/6；探针复跑口令：起容器映射 16379 后带 `-Dengine.probe.valkey.url=redis://192.168.200.200:16379` 跑测试，脚本 `temp/valkey-run-probe.ps1`）
- Streams 事件源结论（2026-12-22）：Valkey 的 `valkey-stream` SPI 复用 Redis Streams 实现，不重复实现协议。Valkey 8 已真测 XREAD 续读、消费组 ACK、pending 重领、无 seed 最早起读与裁剪位点续读（5/5）；SPI 门户 3/3。保留限制见 Redis 模块文档。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
