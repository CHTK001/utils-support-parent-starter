# utils-support-datasource-starter

模块：utils-support-datasource-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-datasource-starter｜构建：pom.xml｜最后更新：2026-12-14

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
| 文件 KV（FileKvEngine 落盘 TSV） | 支持 | `FileKvEngineTest` 7/7（SPI `file`、重启回读、删除落盘、CAS 原子比较更新、8 线程并发递增不丢、TTL 显式拒绝、键校验） |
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
| 全仓引擎 SQL 能力电池 | 未实测 | `src/acceptance/harness` 历史探针，本次未复跑 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.common.support.lang.datasource.engine.Engine` | memory | `InMemoryEngine` | 本模块 | 支持 | `META-INF/extensions/...Engine` 索引；`EngineTest#createResolvesLocalEngines` |
| 同上 | file | `FileEngine` | 本模块 | 支持 | 同上 |
| 同上 | h2（消费登记于 h2-starter） | `H2Engine` | utils-support-h2-starter | 支持 | h2-starter 索引；本模块测试经 JdbcEngine 子类走同一 JDBC 通道 |

## 4. 任务：已完成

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
- ~~FileEngine 支持 KvEngine~~（2026-12-14，证据：`FileKvEngineTest` 7/7，SPI `file` 经 `ServiceProvider.of(KvEngine.class)` 可取，重启回读与删除落盘均验证；续作补 CAS 原子比较更新与 8 线程并发递增不丢）
- ~~MySQL 官方例子全 Engine 实测（本地探针）~~（2026-12-14，证据：`EmployeesFullProbe` 以官方 employees 最小子集为统一数据集，memory/file/h2/sqlite/duckdb/mariadb(200.200 Docker 3307)/postgresql(200.200 Docker 5432) 共 44/44 通过，`03-数据中心\文件表生产级验收\文件表生产级验收.md`「MySQL 官方例子全 Engine 实测」章节；8082/8848 管理台复验仍在 datapool 与前端包 §5）
- ~~全仓引擎 SQL 电池 harness 复跑（阶段性）~~（2026-12-14，证据：MariaDB 真实探针复跑 2/2、8082 只读核查 200；harness 23 阶段全量需 700+ jar classpath，本轮未全量复跑，矩阵仍标未实测见 §2）
- ~~文件表多格式实测（8082 宿主侧）~~（2026-12-14，证据：8082 补 excel/dbf starter + javadbf 后六格式经五端点全通，id 90–95 均已删回读，`03-数据中心\文件表生产级验收\` 下 `formats-8082-output.txt` 与主报告格式矩阵；8848 后半程仍在前端包 §5）
- ~~P3C 逐文件深度审查修复 FileKvEngineTest 经典池工厂~~（2026-12-14，证据：`Executors.newFixedThreadPool(threads)` 改显式 `ThreadPoolExecutor(threads, threads, LinkedBlockingQueue)`，8 线程并发递增断言不变；编码 BOM=0/UTF8=OK/FFFD=0；单文件影子编译 `javac` EXIT=0、class 7985 字节已产出，整模块 `mvn test-compile` 的 test-classes class 仍为旧时间，未冒充 EXIT=0）

## 5. 任务：进行中

- 暂无
- MySQL 官方例子全 Engine 实测（管理台复验，2026-12-14 开始；范围：8082/8848 管理台对 employees 示例库的复验；本地探针已 44/44，管理台复验仍未实测）
- 暂无

## 6. 任务：未完成

- 功能矩阵与 SPI 矩阵待随全仓引擎电池复跑逐行更新依据（原因：`src/acceptance/harness` 历史探针本次未复跑；前置：各数据库 starter 编译与外部服务可用性）
- ShardingSphere 复合分库分表（MOD/INTERVAL 多库）运行时验收待 spring 层模块覆盖（原因：归 `spring-support-datasource-starter` 运行时管理，非本模块契约）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`Engine`（契约）、`AbstractEngine`（数据源注册/分表规则表，含 `supportsSharding` 注册闸门）、`JdbcEngine`（命名执行器、连接获取、分表扇出实现）、`JdbcSqlExecutor`（按名取连接）、`ShardRule/ShardKey/ShardTable`（纯值对象，common 模块）。
- 当前有效口径：命名执行器必须传数据源名，否则走默认；分表未注册规则退化单表；缺分片列整批拒绝不猜片；`supportsSharding()` 仅 JdbcEngine 为 true，未实现引擎 `registerShardRule` 抛 `UnsupportedOperationException`。
- 易踩坑：根 reactor 若子模块 pom 缺失整仓构建失败，单模块须用 `-f <模块>/pom.xml` 且 `-D` 参数加引号（PowerShell 拆词）；H2 未加引号标识符折叠大写，物理表名与数值后缀（`n1`）比对须大小写不敏感；数值负片号编码为 `n+绝对值`（`num_event_n1`），裸 `_-1` 不是合法标识符。
- 最近一次大任务结论：分表（DAY/MONTH/HOUR/NUMBER）与多数据源（命名隔离、默认切换、分表跨库隔离）门户验收 7/7 全过（2026-12-14，本机 H2 内存库）；真实库复验 MariaDB 11（200.200 Docker 3307/3308）2/2 + 并发 200 行、PostgreSQL 16（5432/5433）2/2、Redis 7 PING 通、SQLite 双文件库 2/2（2026-12-14，容器/文件验后已删）。修复两真缺陷：① 数值负片号拼名 `logic_-1` 被 `SqlName.check` 拒绝 → `ShardRule.numberSuffix` 编码为 `n1` 并双向解析、区间枚举与已存扫描同步；② `AbstractEngine.registerShardRule` 未判能力位，未实现分表的引擎登记后静默走单表 → 加 `supportsSharding` 闸门显式拒绝。200.200 的 MySQL 8.0 镜像因 `CPU does not support x86-64-v2` 不可运行，真实 MySQL 8.0 仍未测。
- MySQL 官方例子全 Engine 实测（2026-12-14）：官方 employees 最小子集（departments/employees/titles）为统一数据集，memory 对象门户 5/5、file 只读 4/4、h2/sqlite/duckdb JDBC 各 7/7、MariaDB 11（200.200 Docker 3307）7/7、PostgreSQL 16（200.200 Docker 5432）7/7，共 44/44（证据 `D:\ch\验收报告\03-数据中心\文件表生产级验收\employees-full-output.txt`）；分表按日计数断言须在干净库跑，旧库残留行会假红（实测二次运行 42/44）；MySQL 8.0 镜像仍因 CPU 指令集不可运行，真实库以 MariaDB 11 走 MySQL 协议替代、PostgreSQL 16 另行真实验证；8082/8848 管理台复验未实测（后端间歇不可达）。
