模块：utils-support-duckdb-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-duckdb-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：DuckDB嵌入式OLAP数据库ORM（utils-support-duckdb-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-duckdb-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.flyway.ScriptConverter、com.chua.common.support.lang.datasource.meta.MetaData、com.chua.datalake.support.spi.sink.DataSink、com.chua.datasource.support.engine.ReactorEngine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.flyway.ScriptConverter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.MetaData（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.sink.DataSink（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.ReactorEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | duckdb | com.chua.duckdb.support.engine.DuckDBEngine | utils-support-duckdb-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.flyway.ScriptConverter | duckdb | com.chua.duckdb.support.flyway.DuckdbScriptConverter | utils-support-duckdb-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.MetaData | duckdb | com.chua.duckdb.support.meta.DuckdbMetaData | utils-support-duckdb-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | duckdb-log | com.chua.duckdb.support.sink.DuckDbLogSink | utils-support-duckdb-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | duckdb | com.chua.duckdb.support.engine.DuckDBReactorEngine | utils-support-duckdb-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~接通用 JDBC 外键**读**路径（`meta().fk()`），并补 `supportsForeignKey()`~~（2026-12-21，证据：`DuckdbMetaData.fk()/fk(String)` 由抛异常改为返回 `JdbcMetaForeignKey`，能力位 true。独立探针 `FkProbe` 真实 DuckDB 验证：建表内联声明外键后 `list()` 能读回引用表 `parent` 与引用列 `id`。**写路径不受支持**：DuckDB 不接受 `ALTER TABLE ... ADD CONSTRAINT` / `DROP CONSTRAINT`，`add()/drop()` 在发语句前显式拒绝）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：datalake Sink 契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DuckDBEngine、DuckDbLogSink、DuckdbMetaData（`table/view/index/fk`）、DuckDBReactorEngine、DuckdbScriptConverter
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 外键口径（2026-12-21 实测）：**只能在 `CREATE TABLE` 时内联声明**，不支持 `ALTER TABLE ... ADD CONSTRAINT/DROP CONSTRAINT`；读路径可用。**DuckDB 不保留 `CONSTRAINT` 自定义名**，会自己生成 `<表>_<列>_<列>_fkey`（实测 `child_parent_id_id_fkey`），按名查询必须用读回来的实际名——不要假定你声明的名字会被保留。
- 最近一次大任务结论：2026-12-21 接外键读路径（探针 15/15 中 DuckDB 部分全过）

- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
