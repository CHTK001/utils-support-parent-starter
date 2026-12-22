模块：utils-support-debezium-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：Debezium CDC 集成，基于 Debezium Engine（utils-support-debezium-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.directory.PolledDirectory、com.chua.datalake.support.spi.collection.PassiveCollector；消费 SPI：com.chua.datasource.support.config.debezium.DebeziumConnectorConfig、com.chua.datasource.support.config.debezium.DebeziumEnvironmentSetup
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.directory.PolledDirectory（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.PassiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引（实现明细见 §3） |
| 数据湖服务配置装配（`ConfigurableCollector`） | 支持 | `DebeziumPassiveCollector` 无参构造 + `configure(Map)`：直接 Debezium 属性 + `connector/host/port/user/password/database/tables/topicPrefix/listenPath/fromPosition/properties` 别名；200.200 数据湖服务配置真实启动 |
| CDC 信封元数据与状态计数 | 支持 | `_cdc_key`/`_cdc_pk`/`_cdc_position` 追加；默认 `decimal.handling.mode=string`；`status` 含 received/delivered/failed/dropped/queueDepth；200.200 实测 received=7、delivered=7 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.directory.PolledDirectory | debezium | com.chua.debezium.support.directory.DebeziumPolledDirectory | utils-support-debezium-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.PassiveCollector | debezium | com.chua.debezium.support.collector.DebeziumPassiveCollector | utils-support-debezium-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.config.debezium.DebeziumConnectorConfig | - | -（消费） | utils-support-debezium-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter/src/main/java/com/chua/debezium/support/directory/DebeziumPolledDirectory.java |
| com.chua.datasource.support.config.debezium.DebeziumEnvironmentSetup | - | -（消费） | utils-support-debezium-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter/src/main/java/com/chua/debezium/support/directory/DebeziumPolledDirectory.java |

## 4. 任务：已完成

- ~~`DebeziumPassiveCollector` 接入数据湖服务配置与时间回溯 CDC~~（2026-12-22，证据：无参构造 + `ConfigurableCollector.configure(Map)`，`DebeziumConfigProbe` 验证 PostgreSQL 配置归一；200.200 真实 PG 16 容器测试服务收到 INSERT/UPDATE/DELETE 7 条并全部投递，`TravelHistorySink` 落 7 条 `db-change`、UPDATE 差分 `amount,name`、同 PK `pkHash`、版本链与回滚预览均通过；`temp/datalake200200/verify-cdc.mjs` 24 项全过；验后服务/编排/容器已清理）
- ~~PostgreSQL CDC 真实订阅复验~~（2026-12-15，证据：200.200 临时 PG 16（5434，wal_level=logical，库 `cdc_test`）上 `DebeziumCdcEngine` 探针 `available=true`、订阅收到 3 条 INSERT、位点推进为 `{"lsn_proc":27341384,...}`、`PG_ENGINE_PASS`；同轮修 `table.include.list` 三段式缺陷（PG connector 只认 `schema.table`，下发 `库.schema.表` 会让该正则整条不匹配任何表 → 恒零事件）；探针 `temp/cdc-live/PgEngineProbe.java`、输出 `temp/cdc-live/pg-engine.log`，临时容器验后已删）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：PassiveCollector 契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）
- ~~依赖瘦身：Oracle 连接器降为 provided，MySQL/PostgreSQL/SQLServer 改显式 runtime~~（2026-12-14，证据：源码仅以字符串类名引用 OracleConnector（DebeziumConnectorDefaults:248），其 compile 传递的 infinispan-component-annotations 与 protostream-processor 本地仓无 jar；重装后 datapool `mvn -o compile` BUILD SUCCESS 且 `dependency:tree -Dincludes=org.infinispan` 零命中；需要 Oracle CDC 的部署壳须以 runtime 显著式声明 debezium-connector-oracle 并补齐 Infinispan）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DebeziumPassiveCollector、DebeziumPolledDirectory
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：① PG `table.include.list` 只认 `schema.table`，下发 `库.schema.表` 三段式会让该正则整条不匹配任何表（表象是流已启动、位点前进但零事件）；库级过滤用 `database.include.list`/`database.dbname`；② `snapshot.mode=no_data` 从「启动时刻的最新 LSN」起流，订阅启动前完成的写入不会补发——验收探针必须「先等引擎就绪再写，或按固定节奏持续写入」，否则把时序问题误判成零事件；③ publication 不存在时错误只在 attempt 日志里（`publication "dbz_publication" does not exist`），表现为反复重启 + 零事件；④ MySQL 缺 `topic.prefix` 与 `database.server.id` 会启动即失败，归一入口是 `DebeziumConnectorDefaults`。
- 最近一次大任务结论：2026-12-22 数据湖服务配置支持 `DEBEZIUM` 被动采集并打通时间回溯：`configure(Map)` 支持直接属性与便捷键，`decimal.handling.mode=string` 默认；事件追加 `_cdc_key/_cdc_pk/_cdc_position`，`status` 提供 received/delivered/failed/dropped/queueDepth；200.200 真实 PG 16 输出 7 条 DML，`TravelHistorySink` 写 7 条 `db-change`（含完整 before/after、changed、稳定 pkHash）。PostgreSQL 默认 `REPLICA IDENTITY` 只保留主键前像，验收测试表设置了 `REPLICA IDENTITY FULL` 才能得到非主键列的完整前像；生产是否设置需按表权衡 WAL 体积。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
