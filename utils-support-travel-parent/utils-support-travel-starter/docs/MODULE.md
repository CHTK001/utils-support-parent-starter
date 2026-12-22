模块：utils-support-travel-starter｜仓库：utils-support-parent-starter｜路径：utils-support-travel-parent/utils-support-travel-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

时间回溯核心：以 append-only 原始记录（{@code TimeRawRecord}）保存数据库行变更、数据湖事件等需要按时间回溯的载荷，提供「按位点 / 按落库时间 / 按行」的读面与策略清理。

- **依赖方向**：本模块只依赖 `utils-support-common-starter`（Engine 分片契约、SPI、Json）与 `utils-support-datalake-sink-starter`（Sink 契约）；不依赖任何 `spring-*` 或业务 starter。
- **边界**：归本模块的是「记录模型 + 存储门户 + 捕获门户 + 逐列差异 + 清理提供方」；REST 装配、数据源台账、捕获启停编排、权限与脱敏归 spring/业务侧（`spring-support-travel-starter`）。数据湖管线本身、订阅重放业务仍归 datalake。
- **装配入口**：无 Spring 自动配置；实现经 `META-INF/extensions/com.chua.travel.spi.TimeRawEngine` 登记，取用 `ServiceProvider.of(TimeRawEngine.class).getExtension("jdbc")`；需数据源的实现由宿主 `withDataSource(...)` 接线。
- **协作契约**：`ChangeCapture` 消费 `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine`（按协议名路由，MySQL/PG/SQL Server/Redis/File）；`TravelHistorySink` 以 `history` 别名实现数据湖 `DataSink`，只写不读。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 原始记录模型（多时间语义 + 行像 + 逐列差异 + 过期时刻） | 支持 | `model/TimeRawRecord`、`model/TimeRawQuery`、`diff/RowDiffer` |
| 内存引擎（分片形状与 JDBC 一致） | 支持 | `engine/MemoryTimeRawEngine`（SPI `memory`，`supportsSharding=true`） |
| JDBC 引擎（分片表 + 计数表 + 策略清理） | 支持 | `engine/JdbcTimeRawEngine`（SPI `jdbc`）；`mvn -o -q compile -pl ... -am` EXIT=0 |
| 查询期跳过过期记录 | 支持 | `MemoryTimeRawEngine#matching` / `JdbcTimeRawEngine#matching` |
| 策略清理（过期 / 保留天数 / 最大条数） | 支持 | `CleanPolicy` + 两实现 `cleanable/purge`；`TravelCleanProvider` 接入 `CleanFlow` |
| 数据湖回溯 Sink（只写，普通事件 + CDC 行变更） | 支持 | `sink/TravelHistorySink`（SPI `history`）；普通信封写 `kind=datalake-event`，CDC 信封（`_cdc_*` + `before`/`after`）归为 `kind=db-change` 并计算 `pkHash`、`changed`、`position`、`tags[cdc]`；未接线引擎时返回 false 不伪造成功 |
| 变更捕获门户 | 支持 | `spi/ChangeCapture`、`spi/CaptureConfig` |
| CDC 捕获实现（CdcEngine → 记录） | 支持 | 本模块 `CdcChangeCapture`（SPI `cdc`）；真实源库链路见 §6（PostgreSQL 已由数据湖 DEBEZIUM 被动采集路径实测） |
| Redis 存储实现（自建分片 + 行级过期） | 支持 | `utils-support-redis-starter` 的 `RedisTimeRawEngine`（SPI `redis`）；真实 Redis 链路未实测 |
| File 存储实现（分片 JSONL + 重启载入 + 清理重写） | 支持 | `FileTimeRawEngine`（SPI `file`）；真实文件系统测试 1/1 |
| 单测（门户级） | 支持 | `TimeRawEnginePortalTest` 3 run / 0 fail / 0 error / 0 skipped；`TravelHistorySinkPortalTest` 3 run / 0 fail / 0 error / 0 skipped，@Test 各 3 一致 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.travel.spi.TimeRawEngine` | `jdbc` | `JdbcTimeRawEngine` | 本模块 | 支持 | `META-INF/extensions/com.chua.travel.spi.TimeRawEngine` |
| `com.chua.travel.spi.TimeRawEngine` | `memory` | `MemoryTimeRawEngine` | 本模块 | 支持 | 同上 |
| `com.chua.travel.spi.TimeRawEngine` | `redis` | `RedisTimeRawEngine` | `utils-support-redis-starter` | 支持 | `META-INF/extensions/com.chua.travel.spi.TimeRawEngine`（多 jar 同名索引合并） |
| `com.chua.travel.spi.TimeRawEngine` | `file` | `FileTimeRawEngine` | 本模块 | 支持 | 同上索引 |
| `com.chua.datalake.support.spi.sink.DataSink` | `history` | `TravelHistorySink` | 本模块 | 支持 | `META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink` |
| `com.chua.travel.spi.ChangeCapture` | `cdc` | `CdcChangeCapture` | 本模块 | 支持 | `META-INF/extensions/com.chua.travel.spi.ChangeCapture`；真实源库未实测 |
| `com.chua.travel.spi.ChangeCapture` | `jdbc-diff` | `JdbcDiffCapture` | 本模块 | 支持 | 同一索引；真实 H2 轮询比对测试 1/1 |
| `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine`（消费） | `mysql` / `postgresql` / `sqlserver` / `redis` / `file` | Debezium / Redis / File 实现 | 既有模块 | 支持 | `Engine#cdcEngine()` 按方言协议名路由 |

## 4. 任务：已完成

- ~~建立时间回溯核心模块（模型、门户、memory/jdbc 实现、清理提供方、数据湖 Sink）~~（2026-12-17，证据：`mvn -o -q compile -pl utils-support-travel-parent/utils-support-travel-starter -am` EXIT=0；`utils-support-parent-starter/pom.xml` 已登记 `<module>` 与 DM）
- ~~门户单元测试（追加/回溯/行版本/策略清理）~~（2026-12-17，证据：`mvn -o test -f .../utils-support-travel-starter/pom.xml -Dtest=TimeRawEnginePortalTest` → Tests run 3 / Failures 0 / Errors 0 / Skipped 0，@Test 3 一致）
- ~~CDC 捕获实现（`ChangeCapture` 的 `cdc`，经 `CdcEngine` 路由）~~（2026-12-17，证据：本模块 `CdcChangeCapture` 随 travel-starter 编译 EXIT=0；真实源库未实测）
- ~~Redis 存储实现（自建分片键 + 行级过期）与共用匹配/编解码（`TimeRawMatcher`/`TimeRawCodec`）~~（2026-12-17，证据：`utils-support-redis-starter` `mvn -o -q install -f` EXIT=0；实现随该模块发布）
- ~~JDBC 分片实现的真实库门户测试（H2 内存库：写入/回溯/行版本/策略清理/分片盘点）~~（2026-12-17，证据：`JdbcTimeRawEnginePortalTest` 真实 H2 `Tests run: 3, Failures: 0, Errors: 0`；同轮修复清理条件把 Timestamp 拼进 SQL 导致清理恒 0 的缺陷，改用 `?` 绑定）
- ~~带落库时间窗的 JDBC 查询读 0 行（H2 分片名大小写与 `tablesBetween` 不一致）~~（2026-12-18，证据：`JdbcTimeRawEngine#matching` 改为枚举现有分片 + 内存时间窗过滤；spring 统计用例与 travel 11 项测试全过）
- ~~File 存储实现（分片 JSONL + 重启载入 + 清理重写）~~（2026-12-17，证据：`FileTimeRawEnginePortalTest` 真实文件系统 `Tests run: 1, Failures: 0, Errors: 0`）
- ~~TravelHistorySink CDC 信封归一：`_cdc_*` → `kind=db-change`、稳定 pkHash、before/after/changed、position 与 cdc 标签~~（2026-12-22，证据：`TravelHistorySinkPortalTest` 3/3——UPDATE 差分/同 pkHash、DELETE 保留整行前像、普通信封仍为 `datalake-event`；`mvn -o test -f .../utils-support-travel-starter/pom.xml -Dmaven.test.skip=false -DskipTests=false -Dtest=TravelHistorySinkPortalTest` → Tests run 3, Failures 0, Errors 0, Skipped 0, BUILD SUCCESS）
- ~~真实 PostgreSQL CDC → 数据湖 DEBEZIUM 被动采集 → TravelHistorySink → `/v2/travel/**` 全链路~~（2026-12-22，证据：200.200 临时 PG 16 + Debezium 3.6.3，实测 7 条 `public.travel_cdc_demo` INSERT/UPDATE/DELETE 落为 `db-change`；UPDATE `changed={amount,name}`、INSERT/UPDATE 同 `pkHash=5b9d7395dcfeed8413a99f68556ce933`、版本链 `INSERT,UPDATE`、回滚预览含 `versions/operations`；`temp/datalake200200/verify-cdc.mjs` 24 项全通过；验后测试服务/编排/容器/回溯测试行全部清理，store total=0）

## 5. 任务：进行中

- 三仓逐文件效率复核（2026-12-22）：文件加载路径改流式的尝试已撤回；原来的整文件读取失败前不更新当前文件索引，逐行处理会改变部分结果语义，故保持 `Files.readAllLines`。仅检查该路径，不代表本模块所有文件已审阅；未做性能 A/B。

- 变更捕获与多存储实现（2026-12-17 开始）：`cdc` / `jdbc-diff` / `file` 已落本模块，`redis` 随 `utils-support-redis-starter` 发布；外部真实链路验收见 §6。
- spring 装配与端点（2026-12-17 开始）：`spring-support-travel-starter` 负责 DataSource 注入、清洗策略装配、`/v2/travel/**` 端点与 `/v2/delta-history/**` 兼容读取；见该模块 `docs/MODULE.md` §5。

## 6. 任务：未完成

- Redis 引擎的真实链路验收（起 Redis 断言追加/回溯/清理），当前只有编译证据。
- 真实链路验收剩余：MySQL binlog / SQL Server CDC 各一条（PostgreSQL 已由数据湖 DEBEZIUM 被动采集 → TravelHistorySink 实测，见 §4），断言「源表写入 → travel 记录可回溯」，需要真实源库与本批 spring 装配。
- `purge` 的 `limit` 在 JDBC 实现里按分片粒度近似（逐分片 DELETE），非精确上限，文档已注明。

## 7. 上下文说明（大任务后必更新）

- 新代码全部在 `com.chua.travel`：`model`（`TimeRawRecord`/`TimeRawQuery`/`TimeRawWindow`/`TimeRawPage`/`TimeRawStat`/`TimeRawMatcher`/`TimeRawCodec`）、`spi`（`TimeRawEngine`/`ChangeCapture`/`CaptureConfig`/`UrlConfigurableEngine`）、`engine`（`MemoryTimeRawEngine`/`JdbcTimeRawEngine`/`FileTimeRawEngine`）、`diff`（`RowDiffer`/`FieldChange`）、`sink`（`TravelHistorySink`）、`clean`（`TravelCleanProvider`）。
- File 引擎：`<root>/travel_event_<后缀>.jsonl` 每分片一行记录；首次访问全量扫描载入内存索引，清理后「临时文件 + 原子替换」重写受影响分片；单进程单写者、适合中小体量，多实例并发写用 JDBC/Redis。
- **三时间语义不可混**：`eventTime` 源端、`ingestTime` 落库（默认回溯轴与分片键）、`saveTime` 业务写入（0 表示未知，不伪造）。
- JDBC 物理表：逻辑表 `travel_event`，分片 `travel_event_yyyyMMdd`（`ShardKey` 可配），计数表 `travel_seq`；列名避开关键字（`position` 用 `cdc_position`）。分片 DDL 由引擎在建表时写全字段，不复用 `Engine` 的自动推导（事件表结构固定）。
- 读面先按 `ingest` 窗口经 `Engine#shardedQuery` 收窄分片，再在内存侧过滤其余条件；全表无时间窗的百万级扫描不在保障范围。
- 清理门户在 common 的 `com.chua.common.support.task.clean`（`CleanFlow` / `CleanProvider` / `CleanTrigger`），本模块只提供 `TravelCleanProvider`，不在 utils 起常驻线程以外的调度（`scheduled`/`timewheel` 触发器的守护线程由门户管理）。
- 全局规则 §10：本仓「SPI」只指 `ServiceProvider`，不是 JDK `ServiceLoader`；本模块所有扩展点均走 `@Spi` + `META-INF/extensions`。
- 查看页：`@pages/datalake` 的 `/datalake/travel`（`TravelView.vue` + `api/travelApi.ts`），直接消费 `/v2/travel/**`（记录/差异/行版本/回滚预览/分片/清理/捕获）。
- **CDC 事件信封（2026-12-22）**：`DebeziumPassiveCollector` 在 `DataEnvelope.parsed` 写入 `_cdc_op/_cdc_db/_cdc_schema/_cdc_table/_cdc_ts/_cdc_key/_cdc_pk/_cdc_position/before/after/_cdc_raw`；`TravelHistorySink` 识别 `_cdc_*` 后写 `kind=db-change`：主键列优先取 config `pk-columns`，否则 `_cdc_pk`/`_cdc_key` 的键集，`RowDiffer.pkHash` 对同一 PK 的 INSERT/UPDATE/DELETE 保持稳定；`op` 归一 `c/u/d/t → INSERT/UPDATE/DELETE/TRUNCATE`；`eventTime` 取 `_cdc_ts`，`position` 取 `_cdc_position`；`tags.cdc=1`；`_cdc_raw` 放 payload。普通信封保持 `kind=datalake-event`。
- **同别名覆盖（2026-12-22）**：旧 `utils-support-delta-lake-starter` 的 `HistorySink` 与 `TravelHistorySink` 都注册 SPI 别名 `history`；数据湖部署 lib 同时保留旧 delta jar 时旧实现可能抢占。`spring-support-datalake-starter` 的 `datalakeTravelSinkWiring` 对已存在 `TravelHistorySink` 注入 `TimeRawEngine`；若没有，则经 `SinkManager#register(DataSink)` 覆盖注册 `new TravelHistorySink().withEngine(engine)`。200.200 启动日志已见 `已用 TravelHistorySink 覆盖同名 history Sink` 与 `[travel] 回溯 Sink 启动, engine=jdbc`。
- **PostgreSQL 前像完整度（2026-12-22 实测）**：PG 默认 `REPLICA IDENTITY` 只带主键列，UPDATE/DELETE 前像只有 id；实测链路对测试表执行 `ALTER TABLE public.travel_cdc_demo REPLICA IDENTITY FULL` 后才得到完整 `before`（`name=to-delete`、`amount=5.00` 等）。生产接入需按表评估是否设置 `REPLICA IDENTITY FULL`（会增加 WAL 体积），否则只能在 `before` 中拿到主键列；`decimal.handling.mode=string` 使数值列以可读字符串（如 `"10.00"`）输出。
- **有状态引擎一律 `getNewExtension(name)`**：`getExtension` 会复用同一实例（实测测试方法间数据串扰），内存/JDBC 引擎与捕获实现都按新建实例取用。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
