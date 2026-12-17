# utils-support-datasource-starter

模块：utils-support-datasource-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-datasource-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：数据源核心引擎层，提供 `Engine` 基类（AbstractEngine/JdbcEngine/InMemoryEngine/FileEngine）、Lambda 与 SQL 包装器、执行器与方言路由；给各数据库 starter 与上层业务提供统一数据访问门户。
- 依赖方向：上游依赖 `utils-support-common-starter`（契约、Dialect、SPI 基础）与 `reactor-core`/`r2dbc-spi`；下游为各数据库引擎 starter（h2/mysql/postgresql/sqlite 等）及 `spring-support-datasource-starter`。
- 边界：本模块归引擎基类与分表（逻辑表→物理表扇出）逻辑、命名执行器绑定；不归数据库驱动实现（各数据库 starter）、不归 ShardingSphere 复合分片运行时（spring 层 `spring-support-datasource-starter` 的运行时管理）。
- 装配入口：`Engine` SPI 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine`（memory/file 等内置实现在本模块）；各数据库 starter 各自登记实现。
- 协作契约：`Engine.create(String)` / `ServiceProvider` 取实现；`addDataSource(name, EngineDataSource)` 注册命名数据源；`getExecutor(name)` 绑定命名执行器；分表走 `ShardRule` + `shardedQuery/shardedCount/shardedInsert/ensureShardTables`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 内存/文件引擎 CRUD + SQL 视图 | 支持 | `EngineTest`（memory/file 冒烟） |
| 文件 KV（FileKvEngine 落盘 TSV） | 支持 | `FileKvEngineTest` 8/8（SPI `file`、重启回读、删除落盘、CAS 原子比较更新、8 线程并发递增不丢、TTL 落盘尾段+旧两段兼容、键校验） |
| JDBC KV CAS（JdbcKvEngine 原子比较更新） | 支持 | `JdbcKvEngineTest` 4/4（H2 MySQL 模式真表：条件创建只一赢家 8 并发、条件更新/删除值相等守卫、过期键可重建、ttl 保留/改写） |
| 幂等文件模式（FileIdempotentProvider，SPI `file`） | 支持 | `FileIdempotentProviderTest` 4/4（SPI 取用、重放拦截、失败释放、重启回读 DONE）；本模块索引 `META-INF/extensions/...IdempotentProvider` 登记 `file=` |
| JDBC 引擎命名执行器绑定与默认切换 | 支持 | `EngineShardAndMultiDataSourceTest#multiDataSourceIsolationAndDefaultSwitch`，2026-12-14 本机 H2 7/7 |
| 时间分表（DAY/MONTH/HOUR）写入/区间查询/计数/建表 | 支持 | `EngineShardAndMultiDataSourceTest`，2026-12-14 本机 H2 7/7 |
| 数值分表（NUMBER）写入/查询/计数（含负数片 n1 编码） | 支持 | `EngineShardAndMultiDataSourceTest#numberShardingInsertQueryCount`；`ShardRule.numberSuffix/parseNumberSuffix`（common 模块） |
| 未注册分表规则回退单表、缺分片列拒绝、未实现引擎注册拒绝 | 支持 | `EngineShardAndMultiDataSourceTest#ensureShardTablesAndFallbacks` + `#unsupportedEngineDeclaresNoSharding` |
| 多数据源下分表隔离（命名库互不可见） | 支持 | `EngineShardAndMultiDataSourceTest#shardingAcrossNamedDataSourcesIsolated` |
| ShardingSphere 复合分库分表运行时 | 不支持 | 属 spring 层运行时管理（`ShardingRuleManager`），非本模块 `Engine` 契约 |
| 真实数据库（MariaDB 11 @ 192.168.200.200 Docker）分表/命名隔离 | 支持 | `EngineRealDbProbeTest` 2/2（3307/3308 双容器、MySQL Connector）；并发探针 `ConcurrentProbe` 200 行无丢失、双库 8/8 不串库；验后容器已删（2026-12-14） |
| 真实数据库（PostgreSQL 16 @ 192.168.200.200 Docker）分表/命名隔离 | 支持 | `EnginePgProbeTest` 2/2（5432/5433 双容器）；验后容器已删（2026-12-14） |
| Redis 中间件容器可用性（200.200 Docker） | 支持 | redis:7-alpine 6380，`redis-cli PING` 回 PONG（2026-12-14，验后容器已删）；Engine 侧 Redis 引擎契约未在本次范围 |
| 真实数据库（SQLite 双文件库）分表/命名隔离 | 支持 | `EngineSqliteProbeTest` 2/2（双 .db 文件、busy_timeout）；验后文件已删（2026-12-14） |
| 达梦 DM8（核心方言 DmDialect + 任意 JdbcEngine 子类） | 支持 | 核心包 `DmDialect`/`dm.env` + Dialect 索引 `dm`（既有）；达梦只是 JDBC 方言差异，不建独立引擎模块；DmJdbcDriver 由部署侧提供，真实 DM8 库未测 |
| Valkey（Redis 协议薄子类：Engine + KvEngine/Client） | 支持 | `utils-support-valkey-starter`（ValkeyEngine/ValkeyClient extends Redis 同源实现 + 双 SPI 登记）；`ValkeyPortalTest` 3/3 + `ValkeyRealProbeTest` 3/3（200.200 valkey:8 真实同步/响应式/Engine 读写），验后容器已删（2026-12-14） |
| 全仓引擎 SQL 能力电池 | 支持 | `src/acceptance/harness` 已复跑阶段 1/2/4/6/7/8/9/10/11/12/13/14/15/17/18/19/20/21 + 3/5（远端代验后源码还原）；阶段 16/22/23/24 需外部实例未跑 |
| CDC（CdcEngine 契约 + 支持能力位） | 支持 | common `engine.cdc`（CdcEngine/Capability/Event/Handler）+ `Engine.supportsCdc()/cdcEngine()`；`CdcCapabilityPortalTest` 4/4；Debezium 三协议实现（debezium-starter）、Redis/Valkey 键空间实现（redis/valkey-starter）均编译通过；MariaDB binlog 与 Redis 键空间真实订阅均 PASS（2026-12-15；`topic.prefix` 缺失与 `__keyevent` 频道单冒号解析越界两缺陷已修）；2026-12-16 三家在同一份修复后代码上复跑全 PASS（MariaDB `CDC_LIVE_PASS` 5 事件含 INSERT/UPDATE/DELETE、Redis `REDIS_CDC_LIVE_PASS` 2 事件、PostgreSQL `PG_CDC_LIVE_PASS` 3 事件，均 `failures=0`） |
| CDC PostgreSQL 真实订阅 | 支持 | 2026-12-15 `PG_CDC_LIVE_PASS`（INSERT/UPDATE/DELETE 三事件全到，`events=3 failures=0`）。定位并修掉两处产品缺陷：① `DebeziumCdcEngine` 给 PG 下发了 `database.include.list` —— pgoutput 解码 RELATION 时 `TableId` 的 catalog 为 null，而库白名单过滤器按 catalog 判定，`PostgresSchema.isFilteredOut` 于是把所有表判为「已过滤」并跳过关系登记，变更在进入 handler 前被丢弃（表象：`running=true` 却零事件，只有 `Relation '<oid>' is unknown`）；② `CdcEvent` 用 `Map.copyOf` 拷贝 before/after，遇到 null 列值（如 DELETE 的非键列）直接抛 NPE 让回调失败。分层判据：同发布 `pg_recvlogical` 收到 Relation+元组 204 字节；去掉 `database.include.list` 后首条插入 600ms 内到达；`CdcCapabilityPortalTest` 4/4 回归 |
| CDC 跨 schema / 跨库过滤 | 支持 | 2026-12-16 `PG_CROSS_SCHEMA_PASS`（订阅 `cdc2.t_cross`，INSERT/UPDATE/DELETE 全到）。修掉两处过滤缺陷：① PG 的 `schema.include.list` 原写死 `public`，订阅非 public schema 整表被过滤；② MySQL 族 `database.include.list` 未并入表名里的库前缀（跨库订阅静默零事件）。两处改为按调用方表名推导 |
| CDC SQL Server 真实订阅 | 支持 | 2026-12-16 `SQLSERVER_CDC_LIVE_PASS`（SQL Server 2022，`EVENTS=4 OPS=[INSERT, UPDATE, DELETE]`）。修掉三处产品缺陷：① `JdbcUrl.parse` 不认 `jdbc:sqlserver://host:port;databaseName=db` 的分号属性串（连端口都解析失败）；② 库清单属性应为 `database.names`，下发的 `database.dbname`/`database.include.list` 无效；③ URL 里的 `encrypt`/`trustServerCertificate` 未透传，驱动 10.x+ 默认 `encrypt=true` 导致 `PKIX path building failed`。另把 schema history 的适用条件从 MySQL 扩到 SQL Server/Oracle |
| CDC 位点闭环与 TRUNCATE（五处缺陷） | 支持 | 2026-12-16 `CDC_RESUME_PASS`（MariaDB 与 PG 各一次：停采期间写入的事件补发、恢复后事件到达）与 `CDC_TRUNCATE_PASS`（collector 层）。修掉五处：① 偏移键必须是 `[连接器名, 分区]` 复合键（只写裸分区键恒 `hit=0`→从当前位置起流，停采事件全丢）；② MySQL `file/pos` 值必须是字符串；③ PG `lsn` 必须是数字（`Loader` 用 `(Number)` 强转，字符串 `ClassCastException`）；④ MySQL schema history 必须按 `topic.prefix` 持久化（临时文件时带位点重启报 `The db history topic is missing`）；⑤ `t→TRUNCATE` op 映射（需 `skipped.operations=none`，默认 `t` 跳过、空串配置无效） |
| CSV 分段分批导入（全量同步「文件导入」通道底层） | 支持 | `JdbcCsvSpooler`（每 `rowsPerFile` 行落一段、立即 `JdbcCsvLoader` 导入、成功删段、失败留段可 `importPending()` 补导）+ `JdbcCsvLoaders`（按 URL 遍历 SPI、由实现自声明 `supports`，上层不写方言分支）；`JdbcCsvSpoolerTest` 4/4（真实 H2：2500 行分 3 段、跨段顺序、NULL/空串/逗号引号换行往返、新实例补导遗留段、同实例 `close()` 后补导不漏段） |

| 实体↔列映射（注解驱动，JDBC/HTTP 共用） | 支持 | `EntityFieldMapper` 是唯一映射入口：`@TableName`（utils 或 MyBatis-Plus）定表名，`@TableField("col")`/`@TableId("col")` 定列名，`@TableField(exist=false)`/utils `@ColumnIgnore` 排除字段；注解优先、名称匹配兜底 |

## 3. SPI 支持矩阵

> CDC 的逐协议实测、能力边界与未实测清单见能力矩阵：`D:\ch\验收报告\07-平台能力\Engine CDC能力矩阵\Engine CDC能力矩阵.md`

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.common.support.lang.datasource.engine.Engine` | memory | `InMemoryEngine` | 本模块 | 支持 | `META-INF/extensions/...Engine` 索引；`EngineTest#createResolvesLocalEngines` |
| 同上 | file | `FileEngine` | 本模块 | 支持 | 同上 |
| 同上 | h2（消费登记于 h2-starter） | `H2Engine` | utils-support-h2-starter | 支持 | h2-starter 索引；本模块测试经 JdbcEngine 子类走同一 JDBC 通道 |
| `com.chua.common.support.lang.datasource.engine.cdc.CdcEngine` | mysql/postgresql/sqlserver | `DebeziumCdcEngine` | utils-support-debezium-starter | 支持 | debezium-starter 索引三行；探针查变量 + 订阅复用 `DebeziumPassiveCollector` 归一化；**MariaDB 11 / PostgreSQL 16 / SQL Server 2022 三家真实订阅均 PASS**（`CDC_LIVE_PASS` / `PG_CDC_LIVE_PASS` / `SQLSERVER_CDC_LIVE_PASS`）；MariaDB 与 PG 位点闭环 `CDC_RESUME_PASS`；TRUNCATE 在 collector 层 PASS（需 `skipped.operations=none`）；Oracle 真实订阅未实测 |
| 同上 | redis | `RedisCdcEngine` | utils-support-redis-starter | 支持 | redis-starter 索引；键空间通知探针 + psubscribe 订阅 |
| 同上 | valkey | `ValkeyCdcEngine` | utils-support-valkey-starter | 支持 | valkey-starter 索引；整类复用 RedisCdcEngine；valkey:8 真实订阅 PASS（`VALKEY_CDC_LIVE_PASS`，INSERT/DELETE，2026-12-16） |
| `com.chua.datasource.support.csv.JdbcCsvLoader` | mysql | `MysqlCsvLoader` | 本模块 | 支持 | 索引 `META-INF/extensions/com.chua.datasource.support.csv.JdbcCsvLoader`；`JdbcCsvLoaderTest` 5/5（五方言可枚举、按名取用、跨方言互斥、未注册方言 null、`csvCell` 的 MySQL 转义）；真实 `LOAD DATA LOCAL INFILE` 落库未实测 |
| 同上 | mariadb | `MariadbCsvLoader` | 本模块 | 支持 | 同索引；复用 MySQL 语句与转义，只换 URL 前缀；真实落库未实测 |
| 同上 | postgresql | `PostgresqlCsvLoader` | 本模块 | 支持 | 同索引；pgjdbc 类型按类名反射（不携带驱动）；真实 `COPY ... FROM STDIN` 落库未实测 |
| 同上 | h2 | `H2CsvLoader` | 本模块 | 支持 | 同索引；`CSVREAD('文件', NULL, 'charset=UTF-8')` + `INSERT ... SELECT`，**真实 H2 落库已实测**（`JdbcCsvSpoolerTest` 4/4：2500 行分 3 段、NULL/空串/逗号引号换行往返、遗留分段补导） |
| 同上 | duckdb | `DuckdbCsvLoader` | 本模块 | 支持 | 同索引；`COPY ... FROM 'file' (FORMAT CSV, HEADER true)`，`TRUNCATE` 由 `DELETE FROM` 覆写；真实 DuckDB 落库未实测 |
| `com.chua.common.support.lang.datasource.kv.KvEngine` | file | `FileKvEngine` | 本模块 | 支持 | 索引 `...kv.KvEngine`；`FileKvEngineTest` 8/8（含 CAS + TTL 落盘尾段） |
| 同上 | jdbc | `JdbcKvEngine` | 本模块 | 支持 | 索引 `...kv.KvEngine`；**需带参取用** `getNewExtension("jdbc", dataSource)`，`getExtension("jdbc")` 按契约返回 null；`JdbcKvEngineTest` 4/4（H2 真表 CAS + TTL）；宿主走 Spring 数据源时用 `bean-jdbc`（spring-support-datasource-starter） |

## 4. 任务：已完成

- ~~实体映射注解化（`@TableName` / `@TableField` / `@TableId` / `@ColumnIgnore`，JDBC 与 HTTP 共用一份规则）~~（2026-12-16，证据：`EntityFieldMapper` 公开并注解化、`AbstractEngine.resolveTableName/entityRow` 改为注解优先；`HttpEntityMappingTest` 5/5；datasource-starter 回归 `Tests run: 141, Failures: 0, Errors: 0, Skipped: 6`（skip 为既有真实库探针），BUILD SUCCESS）

- ~~Engine 分表/分库/多数据源验收~~（2026-12-14，证据：`EngineShardAndMultiDataSourceTest` 7/7 本机 H2 全过；修复负数片号 `num_event_-1` 非法物理名与未实现引擎注册放行）
- ~~Engine 真实数据库复验（200.200 Docker MariaDB 11）~~（2026-12-14，证据：`EngineRealDbProbeTest` 2/2 双容器真实链路；并发探针 200 行分表写入 + 双库交叉读写无串库；全局/项目规则已改至 200.200 Docker）
- ~~Engine 继续测试（200.200 Docker PostgreSQL 16 + Redis 7）~~（2026-12-14，证据：`EnginePgProbeTest` 2/2 双容器真实链路；Redis PING 回 PONG；三容器验后已删、远端 `containers/json?all=true` 回 `[]`）
- ~~Engine 继续测试 SQLite（双文件库）~~（2026-12-14，证据：`EngineSqliteProbeTest` 2/2；系统属性门控、无属性跳过；验后 .db 文件已删）
- ~~Engine 生产级测试验收~~（2026-12-14，证据：报告 `07-平台能力\Engine\Engine生产级测试验收报告.md`，surefire 合计 18/18 + 并发 PASS，四容器验后已删回 `[]`）
- ~~Engine 达到生产级验收~~（2026-12-14，证据：本模块 14 类全量 100/100 + Redis 契约探针 PASS + 194 只读核查 200；报告 §7 已更新为生产级结论，§6 未测项按归属跟进）
- ~~补充 JdbcEngine 子类 DM8 与其它 Engine Valkey~~（2026-12-14，证据：DM8 收敛为核心 `DmDialect`（独立模块已删）；`utils-support-valkey-starter` `mvn -o compile` BUILD SUCCESS，SPI 索引与父 pom 登记齐全）
- ~~Valkey 深度实现（KvEngine + Client + JUnit）~~（2026-12-14，证据：`ValkeyPortalTest` 3/3 + `ValkeyRealProbeTest` 3/3 全过，200.200 valkey:8 真实链路，容器验后已删）
- ~~文件表生产级验收收口清理~~（2026-12-14，证据：后端链路 15/15 与浏览器 `20-`~`50-` 真点通过见 `03-数据中心\文件表生产级验收\文件表生产级验收.md`；`filetable-prod-users` id=82 与复验 `filetable-prod2-users` id=83 均已真实删除并回读不存在、台账 14→13；复验后半程（表数据/SQL 查看器）未稳定水合，标未实测）
- ~~文件表本地多格式实测~~（2026-12-14，证据：`FileFormatsProbe` 六格式 tsv/json/json5/xlsx/xls/dbf 均 5 行读出 + 只读命中 1,3,4,5 + 写拒绝 + 不变；缺 excel/dbf 实现时显式拒绝已复现；8082 宿主侧同探针待后端恢复，见报告格式矩阵）
- ~~幂等文件模式 FileIdempotentProvider（SPI `file`）~~（2026-12-15，证据：`FileIdempotentProviderTest` 扩展后 5/5（含过期重抢）；影子编译+JUnit launcher isolated classpath 实跑（整模块 testCompile 被无关 `DslManagerTest` 的 h2-starter 依赖缺失阻断，未冒充整模块绿）；common 侧 TTL 判读回归 `IdempotentProviderTest+IdempotentFlowTest` 9/9；本模块索引登记 `file=`）
- ~~KvEngine 能力补齐：FileKvEngine 补 TTL + JdbcKvEngine 补 CAS + 幂等侧 complete 同步 TTL~~（2026-12-15，证据：`FileKvEngineTest` 8/8、`JdbcKvEngineTest` 4/4（H2 真表；条件创建两步原子写法——`ON DUPLICATE KEY ... WHERE` 在 H2 不支持已实测改裸 INSERT+接管 UPDATE）、`FileIdempotentProviderTest` 5/5、common 幂等回归 9/9，合计 26 例 started=succeeded；编码 BOM=0/UTF8=OK/FFFD=0 六文件；整模块 `mvn test` 仍被无关 scatter 示例类与 DslManagerTest 阻断未冒充绿）
- ~~JdbcKvEngine 登记 SPI 名 `jdbc`（带参取用）~~（2026-12-16，证据：索引 `...kv.KvEngine` 加 `jdbc=`；探针 `temp/kv-bean-spi` 断言 `getExtension("jdbc")==null` 且 `getNewExtension("jdbc", dataSource)` 返回 JdbcKvEngine；`process-resources` 后 target 索引与源码一致）
- ~~FileEngine 支持 KvEngine~~（2026-12-14，证据：`FileKvEngineTest` 7/7，SPI `file` 经 `ServiceProvider.of(KvEngine.class)` 可取，重启回读与删除落盘均验证；续作补 CAS 原子比较更新与 8 线程并发递增不丢）
- ~~MySQL 官方例子全 Engine 实测（本地探针）~~（2026-12-14，证据：`EmployeesFullProbe` 以官方 employees 最小子集为统一数据集，memory/file/h2/sqlite/duckdb/mariadb(200.200 Docker 3307)/postgresql(200.200 Docker 5432) 共 44/44 通过，`03-数据中心\文件表生产级验收\文件表生产级验收.md`「MySQL 官方例子全 Engine 实测」章节；8082/8848 管理台复验仍在 datapool 与前端包 §5）
- ~~MySQL 官方例子全 Engine 子类实测~~（2026-12-15，证据：`EmployeesSubclassProbe` 经 `Engine.create(alias)` 取真实子类，h2/sqlite/duckdb/mysql(MariaDB 3308)/postgresql(5433) 子类 SQL 面各 7/7、memory/nitrite 对象面 5/5、file 只读 4/4、tablesaw `store` 读路径 3/3、lucene 读路径 4/4（删除段失败 1 项如实保留）、本地补测 parquet 4/4、rocksdb 3/3、http 2/2；16 个外部实例别名 SKIP；自有容器验后已删。证据 `employees-subclass-output.txt` 与主报告「全 Engine 子类实测」节）
- ~~全仓引擎 SQL 电池 harness 复跑（阶段性）~~（2026-12-14，证据：MariaDB 真实探针复跑 2/2、8082 只读核查 200；harness 23 阶段全量需 700+ jar classpath，本轮未全量复跑，矩阵仍标未实测见 §2）
- ~~harness 子集复跑 1/2/4/6/7/13/21~~（2026-12-15，证据：`EngineFunctional` 132/132（修 file 播种三分支与种子隔离、`JdbcUtils` 编入 lib）、`EngineRemaining` 45/45、其余四阶段全 PASS，`ACCEPTANCE_RESULT=PASS`；prepare-classpath 离线解析失败改复用现成 lib，阶段三/五需本机 MySQL/Redis、22/23/24 需外部实例按 SKIP 语义未跑）
- ~~harness 剩余可跑阶段 8/9/10/11/12/14/15/17/18/19/20 + 管理台只读面~~（2026-12-15，证据：Prometheus 35/35、Influxdb 26/26、Datalake 21/21、RocksdbSeries 17/17、Questdb 30/30、ExternalConfig 45/45、Solr 28/28、Elasticsearch 21/21、Neo4j 25/25、GreptimeDb 30/30、HBase 23/23，`ACCEPTANCE_RESULT=PASS`；8082 `/v1/db` 与 `/v1/db/monitordb/tables` 只读回 200；阶段 3/5/16/22/23/24 需外部实例未跑，管理台 employees 页面级复验仍在前端包 §5）
- ~~文件表多格式实测（8082 宿主侧）~~（2026-12-14，证据：8082 补 excel/dbf starter + javadbf 后六格式经五端点全通，id 90–95 均已删回读，`03-数据中心\文件表生产级验收\` 下 `formats-8082-output.txt` 与主报告格式矩阵；8848 后半程仍在前端包 §5）
- ~~P3C 逐文件深度审查修复 FileKvEngineTest 经典池工厂~~（2026-12-14，证据：`Executors.newFixedThreadPool(threads)` 改显式 `ThreadPoolExecutor(threads, threads, LinkedBlockingQueue)`，8 线程并发递增断言不变；编码 BOM=0/UTF8=OK/FFFD=0；单文件影子编译 `javac` EXIT=0、class 7985 字节已产出，整模块 `mvn test-compile` 的 test-classes class 仍为旧时间，未冒充 EXIT=0）
- ~~harness 阶段 3/5 外部依赖补齐复跑~~（2026-12-15，证据：200.200 MariaDB 3306+Redis 6379 临时容器地址代验，`EngineSeriesKv`/`EngineGaps` 均 `ACCEPTANCE_RESULT=PASS`（阶段五 39/39），harness 地址源码已还原、容器已删；8082 三次 000，管理台页面级复验顺延）
- ~~CDC 真实订阅复验~~（2026-12-15，证据：200.200 开 binlog MariaDB 11（3309）上 `DebeziumCdcEngine` 探针 available=true（三项全过）+ 订阅 INSERT/UPDATE/DELETE 三事件到达、`CDC_LIVE_PASS`、位点推进；根因 `topic.prefix` 缺失已在 `DebeziumCdcEngine.subscribe` 补齐）
- ~~PostgreSQL CDC 订阅复验~~（2026-12-15，证据：200.200 临时 PG 16（5434，wal_level=logical）上 `DebeziumCdcEngine` 探针 `available=true` + 订阅 3 条 INSERT + 位点推进 `{"lsn_proc":27341384,...}`、`PG_ENGINE_PASS`；根因 `table.include.list` 三段式（`库.schema.表`）在 PG connector 下整条不匹配已改为 `schema.table`；探针 `temp/cdc-live/PgEngineProbe.java`，临时容器验后已删）
- ~~Redis 键空间 CDC 订阅复验~~（2026-12-15，证据：200.200 临时 Redis（notify=KEA，6382）上 `RedisCdcEngine` 探针 available=true + 订阅 INSERT/DELETE 到达、`REDIS_CDC_LIVE_PASS`；根因频道名实为 `__keyevent@0__:set` 单冒号分隔、按 `__` 切分越界打死订阅线程已修（事件名按最后 `:`、库名取 `@` 后首个 `:` 区间））

- ~~FileEngine 大表实测（10 万 / 100 万行）~~（2026-12-16，证据：`FileEngineBigProbe` 真实 CSV 造数后经分段模式全链路——10 万行 2MB 加载 859ms/3 段/count 100003、100 万行 28MB 加载 270ms/21 段/count 1000003、过滤 537ms vs 4268ms、尾行点查命中、追加 3 行后 save 0~84ms、关闭重开回读行数与尾行一致；加密 100 万行 19.2s 首轮（逐行 AES-256-GCM）与对/错密钥验证（错密钥 fail-fast `IllegalStateException`，不返回空表）；数据目录验后已删。证据 `03-数据中心\文件表生产级验收\fileengine-big-output.txt` 与主报告「大表实测」节）
- ~~本地子类补测（parquet/rocksdb/http）~~（2026-12-15，证据：`EmployeesLocalSubclassProbe` 三段首跑 `pass=5 fail=1`（parquet 依赖缺失）+ parquet 单段补齐 classpath 后 `pass=4 fail=0`，合计 parquet 4/4、rocksdb 3/3、http 2/2 全过；parquet 需 parquet 1.18.1 家族+hadoop 家族+jts+`log4j-1.2.17`，rocksdb 播种名须与实体表名一致；证据 `employees-local-output.txt`/`employees-parquet-output.txt` 与主报告子类节）
- ~~Lucene 子类无提交索引删除与列名归一修复~~（2026-12-15，证据：`LuceneEngine.hasCommittedIndex` 让无 `segments*` 的目录在读/删/改路径返回空而非抛 `IndexNotFoundException`；`resolveIndexField` 把 wrapper 的下划线列名（`emp_no`）映射回索引驼峰字段名（`empNo`），修前 `del=0`、修后 `del=1` 且剩 4 行、索引侧关键词归零；子类探针复跑 `pass=43 fail=0`；证据 `lucene-delete-output.txt`/`LuceneDeleteProbe.java` 与主报告子类节）

- ~~CDC 三家真实订阅同版复跑~~（2026-12-16，证据：修完 `database.include.list` 与 `CdcEvent` 两处缺陷后，在同一份 `target/classes` 上重跑三家——MariaDB 11（200.200 Docker 3309，`--log-bin/--binlog-format=ROW/--binlog-row-image=FULL`）`CDC_LIVE_PASS`（`EVENTS=5`，含 INSERT/UPDATE/DELETE，`events=5 failures=0`）；Redis 7（6382，`notify-keyspace-events=KEA`）`REDIS_CDC_LIVE_PASS`（`EVENTS=2`，INSERT/DELETE）；PostgreSQL 16（5434）`PG_CDC_LIVE_PASS`（`EVENTS=3`，INSERT/UPDATE/DELETE）；两个容器验后已删，回读只剩他会话的 `charming_lamport`/`datalake-mysql`）
- ~~PostgreSQL CDC 订阅复验（含历史零事件翻案）~~（2026-12-15，结论：**通过**；`PG_CDC_LIVE_PASS`，INSERT/UPDATE/DELETE 三事件全到、`events=3 failures=0`，探针 `temp/cdc-live/PgCdcLiveProbe.java`，容器验后已删）。**根因订正（以实测为准）**：零事件的真凶是 `DebeziumCdcEngine` 给 PG 下发了 `database.include.list` —— pgoutput 解码 RELATION 时构造的 `TableId` 其 catalog 为 null，而库白名单过滤器按 catalog 判定，`PostgresSchema.isFilteredOut` 于是把所有表判为「已过滤」并跳过 `applySchemaChangesForTable`，变更在进入 handler 前被丢弃（表象只有 `Relation '<oid>' is unknown, cannot resolve to table`）。对照证据：同一容器、同发布 `pg_recvlogical` 能收到 204 字节 Relation+元组；仅删掉 `database.include.list` 后首条插入 600ms 内到达。第二处真缺陷：`CdcEvent` 用 `Map.copyOf` 拷贝 before/after，遇 null 列值（DELETE 的非键列）抛 NPE 让回调失败，已改为保留 null 的不可变拷贝。`table.include.list` 三段式不匹配是另一条独立约束（已改为 `schema.table`），与零事件无因果关系。另 `snapshot.mode=no_data` 从最新 LSN 起流，探针须持续写入以免把时序误判成零事件。**2026-12-16 重验**：新起临时 PG 16（5434）后 `PgEngineProbe`（订阅后每 2s 持续写入，避开起流时序）收到 3 条 INSERT、位点推进 `{"lsn_proc":27341384,...}`、`PG_ENGINE_PASS`；`table.include.list` 现为裸名 + `public.<表>` 两段式。临时容器验后已删）

- ~~CSV 直灌 SPI 下沉到本模块并扩展为「文件导入」通道底座~~（2026-12-16，证据：`JdbcCsvLoader` / `JdbcCsvTarget` / `JdbcCsvSpooler` / `JdbcCsvLoaders` + 五方言实现（mysql/mariadb/postgresql/h2/duckdb）与索引落在 `com.chua.datasource.support.csv`，datapool 侧旧包与索引已删除；`truncate()` 默认 `TRUNCATE TABLE`、DuckDB 覆写 `DELETE FROM`；`JdbcCsvLoaderTest` 5/5（五方言可枚举、按名取用、跨方言互斥、未注册方言 null、MySQL `\N`/反斜杠/换行转义）、`JdbcCsvSpoolerTest` 4/4（真实 H2：2500 行按 1000 行分 3 段、跨段顺序、NULL/空串/逗号引号换行往返、新实例 `importPending()` 补导遗留段、**同实例 `close()` 后补导不漏段**——该条修掉 `close()` 把当前分段留在 `currentPart` 导致补导跳过的缺陷）；`mvn -o -f pom.xml clean install -DskipTests` 与 datapool `clean compile`/`test`（经 reactor `-pl`）均 BUILD SUCCESS；新增/改动文件 BOM=0/NOT_UTF8=0/FFFD=0。真实 MySQL/MariaDB/PostgreSQL/DuckDB 落库未实测，见 §6）

- ~~CDC 位点续读 / TRUNCATE / Valkey 订阅补齐~~（2026-12-16，证据：`CDC_RESUME_PASS`×2（MariaDB 11 @3310、PG 16 @5434：`got900=true got901=true`，`replayed50=true` 属 at-least-once 允许重复）、`CDC_TRUNCATE_PASS`（collector 层 `TRUNC_OPS=[, , INSERT, TRUNCATE]`）、`VALKEY_CDC_LIVE_PASS`（valkey:8 @6383，INSERT/DELETE）；五处产品修复见 §2 对应行；探针 `temp/cdc-live/{CdcResumeProbe,TruncateProbe,ValkeyCdcLiveProbe}.java`，三个容器验后已删）

- ~~InMemoryEngine 查询热路径优化~~（2026-12-16，证据：`mvn -o test -Dtest=EngineTest` `Tests run: 6, Failures: 0, Errors: 0`；`mvn -o -q compile` `MVN_EXIT=0`；新增门户用例覆盖降序、IN、LIKE、BETWEEN、范围+升序）

- ~~InMemoryEngine 计数与无排序分页不再物化整表结果~~（2026-12-17，证据：`EngineTest` 7/7、模块全量 `142 run / 0 fail / 0 error / 6 skipped`、`MVN_EXIT=0`；新增用例 `memoryEngineCountAndUnsortedPage` 断言条件计数、无条件计数、无 ORDER BY 第 2 页按插入顺序切片、越界页 total 正确）

- ~~SQL Server CDC 真实订阅验收~~（2026-12-16，证据：`SQLSERVER_CDC_LIVE_PASS`，SQL Server 2022（14330，`MSSQL_AGENT_ENABLED=true`）上库级+表级开 CDC 后 `EVENTS=4 OPS=[INSERT, UPDATE, DELETE]`；三处产品修复见 §2 对应行；探针 `temp/cdc-live/SqlServerCdcProbe.java`，容器验后已删）

- ~~CDC 多表过滤 / 批量背压 / 跨进程续读~~（2026-12-16，证据：`CDC_FILTER_PASS`（订阅 t_a/t_b，t_c 不投递）、`CDC_BURST_PASS`（一次 300 行，300/300、3.9s）、`CDC_CROSS_PROCESS_RESUME_PASS`（A 进程写 700 并落盘位点退出 → 无订阅时写 701 → B 新 JVM 用位点续读，701/702 均到达，700 属 at-least-once 重放）；探针 `temp/cdc-live/CdcExtraProbe.java`，容器验后已删）

- ~~CDC 跨 schema / 跨库过滤与持续写入~~（2026-12-16，证据：`PG_CROSS_SCHEMA_PASS`（订阅 `cdc2.t_cross`，I/U/D 全到）、`CDC_SUSTAINED_PASS`（10 批 × 500 行、批间隔 1s，`arrived=5000/5000`、`costMs=10537`）；两处过滤缺陷（PG schema 写死 public、MySQL 库白名单未并入表前缀）已改为按表名推导；探针 `temp/cdc-live/{PgSchemaProbe,CdcExtraProbe}.java`，容器验后已删）

- ~~CDC 端到端吞吐与门户回归~~（2026-12-16，证据：`CDC_THROUGHPUT_PASS`——4 批 × 5000 行无间隔，`arrived=20000/20000`、`writeMs=453`、`deliveryMs=4564`、≈3986 行/秒（单实例/极小行/本机网络）；`CdcCapabilityPortalTest` 4/4 并补 SQL Server URL 断言（`databaseName=` 与旧 `database=`、端口与 tail、两条非法串）；探针 `temp/cdc-live/CdcExtraProbe.java` throughput 段）

## 5. 任务：进行中

- MySQL 官方例子全 Engine 实测（管理台复验，2026-12-14 开始；范围：8082/8848 管理台对 employees 示例库的复验；本地基类探针 44/44 与子类实测已落，管理台复验仍未实测）

## 6. 任务：未完成

- CSV 直灌真实落库回归（原因：本轮只实测 H2；MySQL `LOAD DATA LOCAL INFILE`、MariaDB、PostgreSQL `COPY FROM STDIN`、DuckDB `COPY` 需各自可用目标库，本轮不允许私自起容器/进程；前置：目标库可用后经 `spring-support-datapool-starter` 的全量同步「文件导入」通道真实调用，断言写入行数与目标表行数）
- 功能矩阵与 SPI 矩阵待随全仓引擎电池复跑逐行更新依据（原因：`src/acceptance/harness` 历史探针本次未复跑；前置：各数据库 starter 编译与外部服务可用性）
- ShardingSphere 复合分库分表（MOD/INTERVAL 多库）运行时验收待 spring 层模块覆盖（原因：归 `spring-support-datasource-starter` 运行时管理，非本模块契约）
- InMemoryEngine 二级索引重建（原因：`buildIndex` 只在 `store()` 触发，写后索引被 `invalidateIndexes` 摘除且不再重建，`tryIndexLookup` 恒回落全表扫描；索引 `Map<Object, List<Object>>` 对高基数字段内存放大 3~5 倍。**范围限定（2026-12-16 核对）**：只影响「直接 `insert` 进 InMemoryEngine」的用法；`CachingEngine` 的只读副本走 `new InMemoryEngine().store(table, rows).index()` 整表重建，索引有效且够用，不在此列。前置：先按真实写查比例定策略——惰性重建还是增量维护，再改索引结构）
- InMemoryEngine 有 ORDER BY 的分页仍全量排序（2026-12-17 记录：无 ORDER BY 的路径已改为「只计数 + 只收集目标页」，不再物化整表；有 ORDER BY 时保留全量过滤 + 稳定排序后切片的原路径——换成 top-K 会改变同键行的相对顺序，属可观测的结果变化，需先确认调用方不依赖稳定顺序再动）

## 7. 上下文说明（大任务后必更新）

- 实体映射统一入口（2026-12-16）：`EntityFieldMapper` 从包内私有升级为 **public**，并成为「行/Map → 实体」与「实体 → 列」的唯一规则源。查找顺序 = 注解列名（`@TableField`/`@TableId`）→ 列名原样 → 全小写 → 下划线转驼峰 → 忽略大小写与下划线的宽松匹配；`@ColumnIgnore` 与 `@TableField(exist=false)` 的字段既不读也不写。JDBC/HTTP 两条链路共用，不要再各写一份 `setFieldValue`。
- 表名解析（2026-12-16）：`AbstractEngine.resolveTableName` 改为**注解优先**（MyBatis-Plus `@TableName` 优先，其次 utils `@TableName`，再回落驼峰转下划线）；`AbstractEngine.entityRow` 改用 `EntityFieldMapper.persistentFields/columnOf`，所以 INSERT 的列名也跟随注解。
- MyBatis-Plus 是**可选依赖**：主代码只按 FQN 反射读取 `@TableName`/`@TableId`/`@TableField`，classpath 没有它们时整条注解规则自动跳过（纯名称匹配继续工作）。**反射读注解必须吞 `Throwable`**——`@TableField` 的 `jdbcType()` 指向 `org.apache.ibatis.type.JdbcType`，只带注解 jar、不带 mybatis 时会抛 `NoClassDefFoundError`，不能让它把整条查询打崩。
- 测试口径：注解驱动映射的门户测试在 `utils-support-http-starter` 的 `HttpEntityMappingTest`（5/5，真实 HTTP 网关 + H2），http-starter 的测试作用域额外声明 `mybatis-plus-annotation` + `org.mybatis:mybatis`（只为让注解值可反射读取）。
- 2026-12-16 重复实现收口：`JdbcSqlExecutor` 与 `FileEngine` 的私有 `setFieldValue` 已改为**委托 `EntityFieldMapper`**（删掉 JdbcSqlExecutor 自带的四层匹配、`findFieldLoose`、`toCamelCase`；FileEngine 不再走 `MethodCache.setValue`），`EntitySchemaDriver` 的表名解析改为直接委托 `AbstractEngine.resolveTableName`（删掉自带的 MyBatis-Plus `@TableName` 读取）。现在「列名→字段」「实体→列名」「表名」各只有一处实现；回归：datasource-starter `141 run / 0 fail / 6 skipped`、http-starter `61 run / 0 fail`。
- 已知测试抖动：`FileEngineTest.concurrentAppendAndScanStaysConsistent` 在共享机高负载下会偶发（实测一轮 303→308 失败、单独跑与整包重跑均 28/28 通过），与映射改动无关（该用例只数行、不读实体）。

- 关键类/入口：`Engine`（契约）、`AbstractEngine`（数据源注册/分表规则表，含 `supportsSharding` 注册闸门）、`JdbcEngine`（命名执行器、连接获取、分表扇出实现）、`JdbcSqlExecutor`（按名取连接）、`ShardRule/ShardKey/ShardTable`（纯值对象，common 模块）。
- 当前有效口径：命名执行器必须传数据源名，否则走默认；分表未注册规则退化单表；缺分片列整批拒绝不猜片；`supportsSharding()` 仅 JdbcEngine 为 true，未实现引擎 `registerShardRule` 抛 `UnsupportedOperationException`。
- 易踩坑：根 reactor 若子模块 pom 缺失整仓构建失败，单模块须用 `-f <模块>/pom.xml` 且 `-D` 参数加引号（PowerShell 拆词）；H2 未加引号标识符折叠大写，物理表名与数值后缀（`n1`）比对须大小写不敏感；数值负片号编码为 `n+绝对值`（`num_event_n1`），裸 `_-1` 不是合法标识符。
- 最近一次大任务结论：分表（DAY/MONTH/HOUR/NUMBER）与多数据源（命名隔离、默认切换、分表跨库隔离）门户验收 7/7 全过（2026-12-14，本机 H2 内存库）；真实库复验 MariaDB 11（200.200 Docker 3307/3308）2/2 + 并发 200 行、PostgreSQL 16（5432/5433）2/2、Redis 7 PING 通、SQLite 双文件库 2/2（2026-12-14，容器/文件验后已删）。修复两真缺陷：① 数值负片号拼名 `logic_-1` 被 `SqlName.check` 拒绝 → `ShardRule.numberSuffix` 编码为 `n1` 并双向解析、区间枚举与已存扫描同步；② `AbstractEngine.registerShardRule` 未判能力位，未实现分表的引擎登记后静默走单表 → 加 `supportsSharding` 闸门显式拒绝。200.200 的 MySQL 8.0 镜像因 `CPU does not support x86-64-v2` 不可运行，真实 MySQL 8.0 仍未测。
- 全 Engine 子类实测补充（2026-12-15）：经 `Engine.create(alias)` 取真实子类的本地可跑项中，memory/nitrite 对象面 5/5、h2/sqlite/duckdb 子类 SQL 面各 7/7、parquet `store` 落盘读回 4/4、rocksdb 3/3、http SQL 往返 2/2、tablesaw `store` 读路径 3/3、lucene 5/5（含删除；已修“无提交索引开目录抛异常”与“下划线列名 vs 驼峰索引字段”两处真缺陷）；外部实例 16 别名维持 SKIP，管理台 employees 页面级复验仍未实测。
- Lucene 子类两处修复口径（2026-12-15，易踩）：① 索引写入用实体 Java 字段名（`empNo`），而 wrapper 的 `where` 是下划线列名（`emp_no`），不归一时精确/范围查询恒查无命中而**读门户因先走内存缓存看不出问题**——判定删/改是否真生效必须看索引层（关键词检索归零）而不是只看对象查询行数；② `DirectoryReader.open` 在内存目录无 `segments*` 时直接抛 `IndexNotFoundException`，读/删/改三处都要按“无段即无数据/无命中”处理，不能当异常暴露。
- FileEngine 分段大表口径（2026-12-16）：默认 10 万行自动切分段、每段 5 万行、1s 定时刷盘；100 万行 CSV（28MB）加载 0.27s（复用已有分段目录）/7.2s（首次解析造段），`count` 全表 3.7s、六分之一命中过滤 4.3s——分段后**无索引、无谓词下推，count/query 都是全段解密扫描**，大表点查别期待毫秒级。加密段逐行 AES-256-GCM 约 3 倍耗时，错密钥读取 fail-fast 抛 `IllegalStateException`，不会静默返回空表。验收复跑务必用**独立数据目录**，复用同一 CSV+`.d` 目录会让行数累计，看起来像引擎算错。
- PG CDC 口径（2026-12-15）：`table.include.list` 对 PG connector 只认 `schema.table`，下发 `库.schema.表` 三段会让该正则整条不匹配 → 恒零事件（已修）；`snapshot.mode=no_data` 从启动时刻最新 LSN 起流，探针须按固定节奏持续写入，避免「插入早于流建立」的假失败。真实链路 3 条 INSERT + 位点推进已过（`PG_ENGINE_PASS`）。
- MySQL 官方例子全 Engine 实测（2026-12-14）：官方 employees 最小子集（departments/employees/titles）为统一数据集，memory 对象门户 5/5、file 只读 4/4、h2/sqlite/duckdb JDBC 各 7/7、MariaDB 11（200.200 Docker 3307）7/7、PostgreSQL 16（200.200 Docker 5432）7/7，共 44/44（证据 `D:\ch\验收报告\03-数据中心\文件表生产级验收\employees-full-output.txt`）；分表按日计数断言须在干净库跑，旧库残留行会假红（实测二次运行 42/44）；MySQL 8.0 镜像仍因 CPU 指令集不可运行，真实库以 MariaDB 11 走 MySQL 协议替代、PostgreSQL 16 另行真实验证；8082/8848 管理台复验未实测（后端间歇不可达）。
- CDC 位点续读的三条硬口径（2026-12-16，最容易被「看起来能用」骗过去）：① **偏移键是 `[连接器名, 分区]` 复合键**（实测字节 `["debezium-passive",{"server":"cdc_test-cdc"}]`），只写裸分区键会恒 `hit=0`、连接器 `No previous offsets found` 后从当前位置起流，停采期间事件静默丢失；② **值类型按协议相反**——MySQL/MariaDB 的 `file/pos` 必须是字符串，PG 的 `lsn` 必须是数字（`PostgresOffsetContext.Loader` 用 `(Number)` 强转，写字符串直接 `ClassCastException`）；③ **MySQL schema history 必须按 `topic.prefix` 持久化**（临时文件时带位点重启报 `The db history topic is missing`）。位点语义是「最后提交的偏移」（`offset.flush.interval.ms` 默认 1s），恢复会重放最近若干事件，属 at-least-once，消费侧必须幂等。**断言写法也要注意**：停采期间写入的事件在种子点之后、必须补发，早期把「不该出现」当断言会得到假阳性。**跨进程续读已实测**：`position()` 落盘 → 新 JVM 传入 `fromPosition`，停采窗口内写入的行会补发（`RESUME_READ_IDS=[700, 701, 702]`）。**过滤清单必须按表名推导**：PG 的 `schema.include.list` 写死 `public` 会让跨 schema 订阅整表被过滤，MySQL 的 `database.include.list` 漏掉表前缀里的库同样静默零事件（两处 2026-12-16 已修，`PG_CROSS_SCHEMA_PASS` 复验）。
- InMemoryEngine 查询热路径口径（2026-12-16，已优化三处 + 两处待办）：谓词与排序项在**查询期预解析**——`MethodCache.getterHandle(clazz, field)` 一次取到 `MethodHandle`，热路径经 `read(row, getter, field)` 取值，不再每行每条件做「类 + 字段名」两次 ConcurrentHashMap 查找；`ORDER BY` 片段由 `compileOrderBys` 解析成 `OrderKey(field, desc, getter)`，比较器里不再出现 `split("\\s+")` 与方向解析（原实现每次比较都重新正则切分）；`IN` / `NOT IN` 的集合常量经 `lookupOf` 在构建期转 `HashSet`（阈值 `IN_SET_THRESHOLD=8`，`Set` 与小集合原样使用）。**仍未做**（§6 跟踪）：① 二级索引只在 `store()` 时 `buildIndex`，此后任何 insert/update/delete 都 `invalidateIndexes` 且**永不重建**，所以「先写后查」的负载下 `tryIndexLookup` 恒回落全表扫描（且只认第一个条件为 `=`）；② `evaluatePage` 先全量过滤 + 全量排序再 `subList`，翻页重做整轮排序（无 limit/offset 下推）；③ 索引结构 `Map<String, Map<Object, List<Object>>>` 对高基数字段是 O(2N) 装箱 + 每键一个单元素列表，内存放大 3~5 倍。**不要再往这条链路加 GPU/向量化**：行对象 + 反射取字段 + `compareTo` 排序 + 字符串 LIKE 都不可向量化，瓶颈是反射与索引缺失而非算力。**实测（2026-12-16，探针 `temp/mem-engine-bench/MemEngineBench.java`，单机共享窗口、5 次取中位、非 JMH）**：① 字段访问 ns/op：直接读字段 11.6 / `MethodCache.getValue` 40.5 / 预解析句柄 9.5（**4.3×**）；② 1 万行排序：旧比较器（比较器内 `split` + 双 `getValue`）194.8 ms → 预编译排序项 20.6 ms（**9.5×**）；③ 端到端 ns/query（结果集 = N/2）：N=100 手写循环 10.8 µs / wrapper 68.6 µs / `querySql("select * …")` **1326 µs**；N=1000 99.2 µs / 104.3 µs（与手写循环打平）/ 2578 µs；N=10000 790 µs / 6754 µs / 28.98 ms。**结论**：「小表在内存里最快」只在 **wrapper 通道**成立（N≈1000 已贴住手写循环的下限）；**SQL 字符串通道在 100 行小表上就要 1.3 ms/查询**，比 wrapper 慢 19 倍、比手写循环慢 123 倍，成本在「每次重新 `parseSelect` + 每行建 `LinkedHashMap`（`MemorySqlAst.project:825`）+ 按列名反射取值」三处，与数据是否在内存无关。若业务确需字符串 SQL，优先做「AST 按 SQL 文本缓存 + 结果行改列名解析一次」；若只走 `query(Class)`，不要再动。**复盘（2026-12-16，撤回「非线性开销」判断）**：分段计时（`temp/mem-engine-bench/{DecomposeBench,SteadyBench,PlumbBench}.java`，均独立 JVM、充分预热、2 轮交替取小）显示**本机微秒级计时不可信**——同一探针同参数两次运行 `filteredList` 分别 42.7 / 16.6 / 14.4 µs（3 倍差距），同一 JVM 内 `list()` 与 `count()`（内部都走 `list()`）差 3~7 倍，连纯 JDK 的 `stream().filter().toList()` 也呈同样的「超线性」形状。故 N=100 与 N=10000 的 per-row 差异是**测量假象，不是引擎缺陷**；本机只能用于同轮 A/B 比值，不能用于绝对微秒数。跨运行方向一致、可引用的只有：无条件下取数 ≈2~4 µs、`resolveTableName` 0.4~1 µs、`gt(SFunction)` 列名解析 0.4~0.9 µs（三者都不是大头）、wrapper 相对手写循环慢 19~45 倍。要可信绝对数需 JMH 或独占机器。
- InMemoryEngine 的生产消费方核对（2026-12-16，决定「SQL 通道要不要优化」的依据）：wrapper 通道的真实消费方是 `CachingEngine`（只读缓存装饰器，`buildCache` 里 `new InMemoryEngine().store(table, rows).index()` 建副本，读走副本的 `evaluateQuery`/`evaluatePage`）；`CachingEngine.querySql` 直通 `delegate`（JDBC），**不在内存侧缓存 SQL**。主源码没有 `Engine.create("memory")`（只有 `src/acceptance/harness` 用），datalake 的 `EngineActiveCollector` 虽可把 `engineType` 配成 `memory` 并每轮 `querySql`，但内存表没有外部数据来源、该配置语义上无意义。**结论：1.3 ms/查询的 `querySql` 通道目前无生产消费方，不做「AST 按 SQL 文本缓存 + 行物化改列名解析一次」的改造**——出现真实调用方（有内存表 + 字符串 SQL 的业务）再动；`CachingEngine` 副本读已吃到本次三处优化的收益。
- SQL Server CDC 的三条前置（2026-12-16 实证）：① **`JdbcUrl.parse` 必须认分号属性串**（`jdbc:sqlserver://host:1433;databaseName=db`；按 `/` 拆会连端口都解析失败）；② 库清单属性是 **`database.names`**，`database.dbname`/`database.include.list` 对它无效；③ **URL 的 `encrypt`/`trustServerCertificate` 必须透传成 `database.encrypt`/`database.trustServerCertificate`**，驱动 10.x+ 默认 `encrypt=true`，自签证书下直接 `PKIX path building failed`。工程侧另两条：容器要 `MSSQL_AGENT_ENABLED=true`（CDC 捕获靠 Agent 作业）、重建表前必须先 `sp_cdc_disable_table`，否则 capture instance 残留、新表不被捕获（表象是订阅建立但零 DML 事件）。3.3G 内存的 200.200 上 SQL Server 2022 可跑（限 2.5G）。
- CDC 真实订阅三家的实测边界（2026-12-15）：**MariaDB binlog、Redis 键空间、PostgreSQL 逻辑复制三家全部 PASS**（`CDC_LIVE_PASS` / `REDIS_CDC_LIVE_PASS` / `PG_CDC_LIVE_PASS`）。PG 曾是「流在跑、探针无事件」的假死现场，判它之前必须分两层取证：① PG 侧用 `pg_recvlogical -S <slot> --start -o proto_version=1 -o publication_names=<pub>` 抓原始字节（能收到 `R` Relation 帧与元组即证明 WAL/逻辑解码/pgoutput/发布/槽位全正常，实测 204 字节）；② 再跑裸 `DebeziumEngine`（不经任何本仓包装）对照，若同样零事件，说明丢在连接器侧而不是本模块包装。**真因是给 PG 下发了 `database.include.list`**：pgoutput 解码 RELATION 时 `TableId` 的 catalog 为 null，库白名单过滤器按 catalog 判定 → `PostgresSchema.isFilteredOut` 把所有表判「已过滤」→ 跳过关系登记 → 变更在进 handler 前丢弃（日志只有 `Relation '<oid>' is unknown`）。同一容器只删这个属性，首条插入 600ms 内即到。禁用「等待时间加长 / 换 slot 名 / 改 snapshot.mode」这类猜法，它们一条都不是原因。另两条硬口径：`publication.autocreate.mode=filtered` 遇到已存在的 FOR ALL TABLES 发布会让引擎启动失败（要么先 `DROP PUBLICATION`，要么用 `all_tables`）；Debezium 缺少 `name` 与 `topic.prefix` 时只报配置无效、看起来像「跑起来了但没事件」。第三处口径：`CdcEvent` 的行拷贝必须容忍 null 值——`Map.copyOf` 遇到 DELETE 的非键列（值为 null）直接 NPE，会让「插入更新都正常、删除永远收不到」。
