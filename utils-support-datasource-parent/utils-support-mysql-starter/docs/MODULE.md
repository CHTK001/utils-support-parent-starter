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

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~给 TiDB 复用 MySQL 的 UserManager（索引追加 tidb 别名，不复制实现）~~（2026-12-19，证据：`mvn -o compile` EXIT=0；索引文件已含两行；真实 TiDB 未实测）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：MysqlDdlProvider、MysqlEngine、MysqlMetaData、MysqlScriptConverter、MysqlSearchEngineImpl、MysqlVectorStorageProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
