模块：utils-support-sqlite-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-sqlite-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：SQLite 数据库支持模块，提供 SqliteDialect、SqlitePolledDirectory 和真响应式 SqliteReactorEngine（utils-support-sqlite-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-sqlite-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 6 个接口、6 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.flyway.ScriptConverter、com.chua.common.support.lang.datasource.meta.MetaData、com.chua.common.support.lang.datasource.meta.SearchEngine、com.chua.common.support.lang.directory.PolledDirectory、com.chua.datasource.support.engine.ReactorEngine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.flyway.ScriptConverter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.MetaData（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.SearchEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.directory.PolledDirectory（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.ReactorEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | sqlite | com.chua.sqlite.support.engine.SqliteEngine | utils-support-sqlite-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.flyway.ScriptConverter | sqlite | com.chua.sqlite.support.flyway.SqliteScriptConverter | utils-support-sqlite-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.MetaData | sqlite | com.chua.sqlite.support.meta.SqliteMetaData | utils-support-sqlite-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.SearchEngine | sqlite | com.chua.sqlite.support.meta.SqliteSearchEngineImpl | utils-support-sqlite-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.directory.PolledDirectory | sqlite | com.chua.sqlite.support.directory.SqlitePolledDirectory | utils-support-sqlite-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | sqlite | com.chua.sqlite.support.engine.SqliteReactorEngine | utils-support-sqlite-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~补 `supportsSearch()`（FTS5 真全文索引一直有实现却没有能力位）~~（2026-12-21，证据：`SqliteMetaData.supportsSearch()=true`。`SearchProbe` 真实 SQLite 验证 FTS5 建/读/删全通；新增 `SqliteMetaPortalTest` 3/3——外键读路径（内联声明的约束名/引用表/引用列/`ON DELETE` 规则）+ FTS5 生命周期 + 能力位如实（`user/permission/trigger/procedure` 全 false，`index/fk/search` 全 true）。SQLite 模块全量 **7/7 BUILD SUCCESS**）

- ~~接通用 JDBC 外键**读**路径（`meta().fk()`），并补 `supportsForeignKey()`~~（2026-12-21，证据：`SqliteMetaData.fk()/fk(String)` 由抛异常改为返回 `JdbcMetaForeignKey`，能力位 true。独立探针 `FkProbe` 真实 SQLite 验证：建表内联声明外键后，`list()` 能读回约束名 `fk_child_parent`、引用表 `parent`、引用列 `id` 与 `ON DELETE CASCADE`。**写路径不受支持**：SQLite 既不接受 `ALTER TABLE ... ADD CONSTRAINT` 也不接受 `DROP CONSTRAINT`（要重建整表），因此 `add()/drop()` 在发语句前显式抛 `UnsupportedOperationException` 并给出指引）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SqliteEngine、SqliteMetaData（`table/view/index/fk`）、SqlitePolledDirectory、SqliteReactorEngine、SqliteScriptConverter、SqliteSearchEngineImpl
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 外键口径（2026-12-21 实测）：**只能在 `CREATE TABLE` 时内联声明**——SQLite 不支持 `ALTER TABLE ... ADD CONSTRAINT`，更不支持 `DROP CONSTRAINT`。读路径可用（`getImportedKeys` 能拿到自定义约束名与 `ON DELETE` 规则）；写路径由 `JdbcMetaForeignKey.supportsAlterConstraint()` 在发语句前拒绝，直接告诉调用方「建表时声明 / 重建表」。**不要试图先试后捕获**：驱动回的是一条无语境的语法错误。
- 检索索引口径（2026-12-21 实测）：SQLite 的 `meta().search()` 是**真 FTS5 全文检索**（`SqliteMetaSearch` 经 `SqliteSearchEngineImpl` 管理 FTS5 虚拟表），`optimize` 会发 `insert into ... values('optimize')` 做段落合并。边界：FTS5 只落在单个 sqlite 文件内（无分片副本）、虚表列一律按文本索引（没有字段映射层，`mappings(...)` 显式抛异常）。
- 测试注意（2026-12-21）：`Engine.create("sqlite")` 返回 **SPI 缓存的共享单例**；一个用例 `close()` 之后，后续用例会拿到「数据源已关闭」的实例。同一测试类里建多个引擎必须用 `ServiceProvider.of(Engine.class).getNewExtension("sqlite")` 取独立实例。
- 最近一次大任务结论：2026-12-21 接外键读路径 + FTS5 能力位，新增门户测试 3/3（全量 7/7）

- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
