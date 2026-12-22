模块：utils-support-mysql-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-mysql-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：MySQL 数据库适配：用户管理、索引管理、R2DBC 驱动、Vector 向量存储（MySQL 8.0+）（utils-support-mysql-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-mysql-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 12 个接口、12 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.ddl.DdlProvider、com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.flyway.ScriptConverter、com.chua.common.support.lang.datasource.meta.MetaData、com.chua.common.support.lang.datasource.meta.SearchEngine、com.chua.common.support.vector.VectorStorageProvider、com.chua.datasource.support.engine.ReactorEngine、com.chua.datasource.support.index.IndexManager 等 12 项；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.ddl.DdlProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DdlProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.flyway.ScriptConverter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.MetaData（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.SearchEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.vector.VectorStorageProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.vector.VectorStorageProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.ReactorEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.index.IndexManager（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.index.IndexManager 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.permission.PermissionManager（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.permission.PermissionManager 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.process.ProcessManager（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.process.ProcessManager 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.slowquery.SlowQueryManager（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.slowquery.SlowQueryManager 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.user.UserManager（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.user.UserManager 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.ddl.DdlProvider | mysql | com.chua.mysql.support.ddl.MysqlDdlProvider | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DdlProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | mysql | com.chua.mysql.support.engine.MysqlEngine | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.flyway.ScriptConverter | mysql | com.chua.mysql.support.flyway.MysqlScriptConverter | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.MetaData | mysql | com.chua.mysql.support.meta.MysqlMetaData | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.SearchEngine | mysql | com.chua.mysql.support.meta.MysqlSearchEngineImpl | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.vector.VectorStorageProvider | mysql | com.chua.mysql.support.vector.MysqlVectorStorageProvider | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.common.support.vector.VectorStorageProvider 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | mysql | com.chua.mysql.support.engine.MysqlReactorEngine | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.index.IndexManager | mysql | com.chua.mysql.support.index.MysqlIndexManager | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.index.IndexManager 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.permission.PermissionManager | mysql | com.chua.mysql.support.user.MysqlPermissionManager | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.permission.PermissionManager 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.process.ProcessManager | mysql | com.chua.mysql.support.process.MysqlProcessManager | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.process.ProcessManager 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.slowquery.SlowQueryManager | mysql | com.chua.mysql.support.slowquery.MysqlSlowQueryManager | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.slowquery.SlowQueryManager 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.user.UserManager | mysql | com.chua.mysql.support.user.MysqlUserManager | utils-support-mysql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.user.UserManager 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.user.UserManager | tidb | com.chua.mysql.support.user.MysqlUserManager | utils-support-mysql-starter | 支持（复用 MySQL 实现，真实 TiDB 未实测） | 同一索引追加 `tidb` 别名（2026-12-19）：TiDB 走 MySQL 兼容的 CREATE USER / GRANT / DROP USER；若 TiDB 版本对 `mysql.user` 读取有差异，`listUsers` 可能返回空而不是报错 |

## 4. 任务：已完成

- ~~八文件限定效率与默认 Locale 语义复核：MysqlSlowQueryManager~~（2026-12-22，证据：全文 1–438 行五维审阅；保留 STAMP_FORMAT 缓存，1 个使用点读取当前 FORMAT Locale，调用时默认时区、null 与 SQL 降级语义不变；模块离线 `compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 对照 30 项通过、EXIT=0；源码及文档 BOM/NOT_UTF8/FFFD=0。未测真实数据库链路与性能 A/B。）

- ~~MySQL 补 `supportsForeignKey()` 能力位并建外键门户测试（能力位与实现脱节收口）~~（2026-12-22，证据：`MysqlMetaData` 补 `supportsForeignKey()=true`（方言实现 `MysqlMetaForeignKey` 一直存在——读 `KEY_COLUMN_USAGE` 联 `REFERENTIAL_CONSTRAINTS`、写 `ALTER ... ADD/DROP FOREIGN KEY`——但既无能力位声明也无任何测试）。新增 `MysqlMetaForeignKeyPortalTest` 3/3、Skipped=0：真实 MariaDB 11 容器上「加外键 → 读回（列映射 + ON DELETE CASCADE / ON UPDATE RESTRICT）→ `get(name)` 与 `fk(name)` 两入口命中 → 删 → 读不到」全链路 + 复合外键按列序展开 + 类级能力位。模块全量 33 例中仅 `DdlProviderTest` 3 例既有失败（跨模块类路径，§7 已录，与本改动无关）。**过程中踩到的既有行为**：引擎无数据源时 `meta()` 回退 `DefaultMetaData`，因此离线能力位断言必须直接落在 `MysqlMetaData` 类上，不能经 `engine.supportsForeignKey()`）
- ~~修 `MetaPermission` 作用域的静默过度授权~~（2026-12-21，证据：`MysqlMetaPermission` 原先 `onTable()` 记录 `table` 却从不使用、`onColumn()` 直接 `return this`、`grant()/revoke()` 恒发 `ON *.*`——调用方以为授了表级权限，实际授的是**全局权限**（过度授权，且本能力此前既无测试也无调用方，长期无人发现）。现改为：`onClause(db, table)` 按作用域拼 `` `db`.`table` ``（table 为 null 才走 `*.*`）、`privilegeWithColumns(...)` 给列级补列清单、`currentDatabase(ds)` 读当前库兜底、标识符反引号加倍防逃逸。两个 Step 改为快照 table/column（构建后改链式状态不影响已构建步骤）。新增 `MysqlMetaPermissionScopeTest` 6/6（全局仅限 null 表、表级必须限定、反引号转义、列清单附加、列级拒绝 ALL、注入尾巴整体包进标识符）；`MysqlMetaData` 补 `supportsPermission()=true`；`clean compile` + 6/6 BUILD SUCCESS）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~给 TiDB 复用 MySQL 的 UserManager（索引追加 tidb 别名，不复制实现）~~（2026-12-19，证据：`mvn -o compile` EXIT=0；索引文件已含两行；真实 TiDB 未实测）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：MysqlDdlProvider、MysqlEngine、MysqlMetaData（`user()`/`permission()`）、MysqlScriptConverter、MysqlSearchEngineImpl、MysqlVectorStorageProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 权限作用域口径（2026-12-21）：`onTable/onColumn` 必须真的决定 `ON` 子句——**不调才是全局 `*.*`**。历史实现在这里只是把值记下来却从不使用，执行时恒发 `ON *.*`，把表级授权静默升级成全局，属安全缺陷。改法：`onClause()` 拼 `` `db`.`table` ``，`privilegeWithColumns()` 给每个权限名补列清单（`ALL` + 列级显式拒绝），标识符反引号加倍。门禁 `MysqlMetaPermissionScopeTest` 6/6 锁住。
- 易踩坑：同模块 `DdlProviderTest` 有 3 例失败属**既有跨模块类路径问题**（它断言能经 SPI 取到 `postgresql` 的 `DdlProvider`，但 `utils-support-mysql-starter` 的 pom 并不声明 postgresql 依赖，SPI 目录里只有 `[DDL-PROVIDER, MYSQL]`），与本模块权限改动无关；要修应在测试侧显式引入实现模块或改为按本模块自有的 `mysql` 断言。
- 外键口径（2026-12-22）：`MysqlMetaForeignKey` 是方言实现（**不是**通用 `JdbcMetaForeignKey`）——读走 `INFORMATION_SCHEMA.KEY_COLUMN_USAGE` 联 `REFERENTIAL_CONSTRAINTS`（比标准 `getImportedKeys` 多给出约束名与引用库表可读元数据），写走 `ALTER TABLE ... ADD CONSTRAINT ... FOREIGN KEY` / `DROP FOREIGN KEY`。MySQL 的外键**建表后仍可增删**，与 SQLite/DuckDB「只能建表时内联」不同。表必须是 `InnoDB`（MyISAM 会静默忽略外键），加外键前从表列需先有索引（`idx_pid`）。
- 离线断言口径（2026-12-22）：**引擎无数据源时 `meta()` 回退 `DefaultMetaData`（全 false）**，所以「方言能力位」必须在 `MysqlMetaData` 类上直接断言，不能经 `engine.supportsForeignKey()`。同时 `Engine.create("mysql")` 返回 SPI 缓存单例，同测试类内多引擎必须用 `getNewExtension` 取独立实例（否则前一个用例 `close()` 后下一个拿到「数据源已关闭」）。
- 最近一次大任务结论：2026-12-22 补 `supportsForeignKey()` 能力位 + 外键门户测试 3/3（真实 MariaDB 11，全生命周期 + 复合外键）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
