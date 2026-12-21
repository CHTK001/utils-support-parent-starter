模块：utils-support-postgresql-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-postgresql-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：PostgreSQL 数据库适配：JDBC、R2DBC 驱动（utils-support-postgresql-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-postgresql-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 6 个接口、6 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.ddl.DdlProvider、com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.flyway.ScriptConverter、com.chua.common.support.lang.datasource.meta.MetaData、com.chua.common.support.vector.VectorStorageProvider、com.chua.datasource.support.engine.ReactorEngine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.ddl.DdlProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DdlProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.flyway.ScriptConverter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.MetaData（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.vector.VectorStorageProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.vector.VectorStorageProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.ReactorEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.ddl.DdlProvider | postgresql | com.chua.postgresql.support.ddl.PostgresqlDdlProvider | utils-support-postgresql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DdlProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | postgresql | com.chua.postgresql.support.engine.PostgresqlEngine | utils-support-postgresql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.flyway.ScriptConverter | postgresql | com.chua.postgresql.support.flyway.PostgresqlScriptConverter | utils-support-postgresql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.meta.MetaData | postgresql | com.chua.postgresql.support.meta.PostgresqlMetaData | utils-support-postgresql-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.MetaData 索引登记；本模块源码含实现类 |
| com.chua.common.support.vector.VectorStorageProvider | postgresql | com.chua.postgresql.support.vector.PostgresqlVectorStorageProvider | utils-support-postgresql-starter | 支持 | META-INF/extensions/com.chua.common.support.vector.VectorStorageProvider 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | postgresql | com.chua.postgresql.support.engine.PostgresqlReactorEngine | utils-support-postgresql-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~补齐 `engine.meta().permission()`：PostgreSQL 权限管理~~（2026-12-21，证据：新增 `PostgresqlMetaPermission`（`information_schema` 三张授权视图读，`GRANT/REVOKE` 按 DATABASE/SCHEMA/TABLE/COLUMN 四种作用域写；列级自动补列清单；`ALL` + 列级显式拒绝；schema 在执行期解析而非构建期，保证离线可构建）；`PostgresqlMetaData.permission()` 由抛异常改为返回实现、`supportsPermission()` 置 true，类注释同步。`PostgresqlMetaPermissionPortalTest` 5/5，其中真实库两条为**作用域反证**：授表 A 后表 B 仍不可读、授列 salary 后列 id 仍不可读；PostgreSQL 16 真实容器 5/5、Skipped=0；模块全量 9/9 BUILD SUCCESS）

- ~~补齐 `engine.meta().user()`：PostgreSQL 角色管理~~（2026-12-21，证据：新增 `PostgresqlMetaUser`（`pg_roles` 读 / `CREATE-ALTER-DROP ROLE` 写；`locked` 映射 `rolcanlogin=false`，`host` 恒 null 不编造——PG 角色不绑来源主机、访问控制走 `pg_hba.conf`；角色名经 `PostgresqlMetaData.quote(...)` 引用、口令经 `literal(...)` 转义，异常文案不回显口令）；`PostgresqlMetaData.user()` 由抛异常改为返回实现、`supportsUser()` 置 true，类注释同步。`PostgresqlMetaUserPortalTest` 4/4（离线三条 + 真实角色生命周期；`finally` 兜底清理）；PostgreSQL 16 真实容器 4/4、Skipped=0；模块全量 `mvn -o test` BUILD SUCCESS；`clean compile` BUILD SUCCESS）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：PostgresqlDdlProvider、PostgresqlEngine、PostgresqlMetaData、PostgresqlMetaUser、PostgresqlReactorEngine、PostgresqlScriptConverter、PostgresqlVectorStorageProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 用户元数据口径（2026-12-21）：PG 没有独立 user 对象，`CREATE USER` 只是 `CREATE ROLE ... LOGIN` 的别名，两者同在 `pg_roles`；`UserDef.locked` 映射 `rolcanlogin=false`（语义上「不是登录账号」而非 MySQL 的「账号被锁」，但这是契约里唯一可解释的对应）；`host` 恒 null —— PG 角色不绑定来源主机，填一个连接地址会被误读成限制项；`passwordLastChanged`/`authenticationPlugin` 在 `pg_roles` 无可靠来源，留 null 不编造。口令用 `PostgresqlMetaData.literal(...)` 转义成字符串字面量（DDL 不接受占位符里的标识符/口令），异常文案只描述语句身份。`drop()` 不吞「角色不存在」的错——PG 里那通常是名字拼错，静默 true 会掩盖。
- 权限元数据口径（2026-12-21）：`onTable/onColumn` **必须真的下发**，不调才是全局。四种作用域对应 `ON DATABASE/SCHEMA/TABLE` + 列清单。读路径合并三张视图（`role_table_grants` / `column_privileges` / `role_usage_grants`），**schema USAGE 必须读**——只授表 SELECT 而不授 schema USAGE 时查询仍被拒，漏读会让运维看到「权限都授了却查不了」。刻意不报：继承来的权限（`pg_auth_members` 摊平会让 REVOKE 改错对象）、owner 隐含权限、`ALTER DEFAULT PRIVILEGES` 默认权限。`onSchema()` 是 PG 特有入口（schema 级授权放不进表名位置）。**构建期不查 `current_schema()`**：`grant()/revoke()` 必须能离线构建，schema 推迟到 `execute()`。
- 易踩坑：**离线断言方言元数据必须先注册数据源**（`JdbcEngine.meta()` 在 `dialect()` 为 null 时回退 `DefaultMetaData`，直接 `new PostgresqlEngine().meta()` 会得到 `DefaultMetaData` 并 `ClassCastException`）。测试用死地址（`127.0.0.1:1`）即可：Hikari 懒连接，前置校验发生在取连接之前。
- 最近一次大任务结论：2026-12-21 补齐 `meta().user()`（PostgreSQL 角色管理），能力位与实际行为对齐
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
