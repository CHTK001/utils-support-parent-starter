模块：utils-support-h2-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-h2-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：H2 嵌入式数据库支持模块：H2Engine、H2MetaData、H2SearchEngine（H2 2.x 无内置 FTS，检索门面降级为普通索引 + LIKE 关键字查询）（utils-support-h2-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-h2-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、4 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.flyway.ScriptConverter、com.chua.common.support.lang.datasource.meta.MetaData、com.chua.common.support.lang.datasource.meta.SearchEngine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.flyway.ScriptConverter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.MetaData（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.SearchEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | h2 | com.chua.h2.support.engine.H2Engine | utils-support-h2-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.flyway.ScriptConverter | h2 | com.chua.h2.support.flyway.H2ScriptConverter | utils-support-h2-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.MetaData | h2 | com.chua.h2.support.meta.H2MetaData | utils-support-h2-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.SearchEngine | h2 | com.chua.h2.support.meta.H2SearchEngineImpl | utils-support-h2-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~补 `supportsProcedure()`（`procedure()` 一直有真实现却没有能力位）~~（2026-12-21，证据：`MysqlMetaData`/`PostgresqlMetaData` 各声明 `supportsProcedure()=true`；MySQL 走 `information_schema.ROUTINES`，PostgreSQL 走 `pg_proc`，两者 `procedure()` 原本就返回真实实现。H2/SQLite/DuckDB/SQLServer 的 `procedure()` 仍抛异常，保持默认 false）

- ~~接通用 JDBC 外键（`meta().fk()`），并补 `supportsForeignKey()`~~（2026-12-21，证据：`H2MetaData.fk()/fk(String)` 由抛异常改为返回 `JdbcMetaForeignKey`，能力位 true。`EngineMetaTest` 新增两例：`foreignKeyLifecycleOnRealH2`（建表 → 加外键 → 读回名字/从表/从列/引用表/引用列/ON DELETE 规则 → `get(name)` 与 `fk(name)` 两条入口命中 → 删 → 读不到）与 `compositeForeignKeyExpandsInColumnOrder`。另补 `supportsSearch()`=true 并锁住降级契约（`searchDegradesToPlainIndexOnSameNamedTable`）与能力位实况（`capabilityFlagsAreHonest`）。H2 模块全量 **29/29 BUILD SUCCESS**。口径：H2 支持 `ALTER TABLE ... ADD/DROP CONSTRAINT`，与 SQLite/DuckDB 不同；`search()` 是普通索引的代称，**索引名必须等于表名**）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：H2Engine、H2MetaData（`table/view/index/fk`）、H2ScriptConverter、H2SearchEngineImpl
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 外键口径（2026-12-21）：`JdbcMetaForeignKey` 在 H2 上读写都可用（`getImportedKeys` + `ALTER TABLE ... ADD/DROP CONSTRAINT`）。**标识符大小写**：`JdbcMetaTable` 用双引号建表时保留原大小写，`getImportedKeys` 的表名参数是大小写敏感匹配，所以读回的是库里真实名（通常小写）；调用方写错大小写会得到空列表而不是报错。
- 检索索引口径（2026-12-21 实测，最易踩）：H2 2.x **已移除内置全文检索**，`meta().search()` 是**降级实现**——`create(name)` 实际执行 `CREATE INDEX name ON name`，即**索引名必须等于已存在的表名**。传一个与表名不同的索引名会直接失败（`EngineMetaTest#searchDegradesToPlainIndexOnSameNamedTable` 用反证锁住）。分词、相关性打分、分片副本都没有对应物，构建器汇总告警而不是静默丢弃；`mappings(...)` 直接抛异常。要真全文检索请用 SQLite FTS5 / Elasticsearch / Lucene。
- 最近一次大任务结论：2026-12-21 接通用 JDBC 外键 + 检索入口能力位并通过真实链路（全量 29/29）


- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
