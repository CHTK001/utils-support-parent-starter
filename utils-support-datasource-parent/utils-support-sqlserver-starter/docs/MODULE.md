模块：utils-support-sqlserver-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-sqlserver-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：SQL Server 数据库适配：JDBC、R2DBC 驱动（utils-support-sqlserver-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-sqlserver-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.flyway.ScriptConverter、com.chua.datasource.support.engine.ReactorEngine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.flyway.ScriptConverter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.ReactorEngine（2 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | sqlserver | com.chua.sqlserver.support.engine.SqlServerEngine | utils-support-sqlserver-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | sqlserver-legacy | com.chua.sqlserver.support.engine.SqlServerLegacyEngine | utils-support-sqlserver-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.flyway.ScriptConverter | sqlserver | com.chua.sqlserver.support.flyway.SqlServerScriptConverter | utils-support-sqlserver-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | sqlserver-legacy | com.chua.sqlserver.support.engine.SqlServerLegacyReactorEngine | utils-support-sqlserver-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.ReactorEngine | sqlserver | com.chua.sqlserver.support.engine.SqlServerReactorEngine | utils-support-sqlserver-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.ReactorEngine 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~补齐 `user()` / `procedure()` / `permission()` / `fk()` 四项能力（此前全部抛 `UnsupportedOperationException`）~~（2026-12-21，证据：新增 `SqlServerMetaUser`（**SQL Server 的两层主体**：数据库用户 `sys.database_principals` + 登录名 `sys.server_principals`；`create` 先 `CREATE LOGIN` 再 `CREATE USER ... FOR LOGIN`）、`SqlServerMetaProcedure`（`sys.procedures`/`sys.parameters`/`sys.types` 读，排除 `parameter_id=0` 的返回值；`sys.sql_modules.definition` 取不到时 body 留 `null` **不伪造**）、`SqlServerMetaPermission`（`sys.database_permissions` 读 + `GRANT/REVOKE` 写，DATABASE/TABLE/COLUMN 三级作用域快照进 Step，`DATABASE::[db]` 语法）；`fk()` 接通用 `JdbcMetaForeignKey`（SQL Server 支持 `ALTER TABLE ... ADD/DROP CONSTRAINT`）。四个入口接线完成、能力位均 true。**真实 SQL Server 2022 容器**：`SqlServerMeta*` **16/16、Skipped=0**（Permission 7 / Procedure 5 / User 4）；含列级与数据库级两条**作用域反证**）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- SQL Server 补 `trigger()` 实现（2026-12-22 开始；范围：`sys.triggers` 读 + `CREATE TRIGGER` 写 + `ENABLE/DISABLE TRIGGER` + 门户测试；SQL Server 无 BEFORE/INSTEAD OF（DML 触发器只有 AFTER），无 FOR EACH ROW（只有语句级），这两类调用要显式拒绝；下一步：真库跑通后回写 §4）

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SqlServerEngine、SqlServerMetaData（`table/view/index/fk/user/procedure/permission`）、SqlServerMetaUser、SqlServerMetaProcedure、SqlServerMetaPermission
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- **SQL Server 的两层主体**（2026-12-21）：登录名（LOGIN）在 `sys.server_principals`、负责认证；数据库用户（USER）在 `sys.database_principals`、负责授权。`MetaData` 是库级入口，`user()` 映射到**数据库用户**；`create(...).withPassword(...)` 必须做两步：`CREATE LOGIN <name> WITH PASSWORD = '<pwd>'` → `CREATE USER <name> FOR LOGIN <name>`，任一步失败要在异常里点明是哪一步。`locked` 尽量关联登录名的 `is_disabled`；无权限读到就留 false，**不编造**。
- **三个真库实测陷阱**（2026-12-21，不写下来一定会再踩）：① `sys.objects.name` **只返回裸对象名**（不带 schema），拿 `dbo.xxx` 去比永远不匹配；② **已授表级 SELECT 后再授列级 SELECT 不报错也不新增记录**（表级已覆盖该列），验证列级作用域必须换一个权限（表级 SELECT + 列级 UPDATE），否则会误判成「列级授权丢了」；③ 新建 `WITHOUT LOGIN` 用户自动带一条数据库级 `CONNECT`，`listByUser` 里它是真实数据。
- **过程体可能拿不到**：`sys.sql_modules.definition` 需要 `VIEW DEFINITION`，取不到时为 `NULL`。`SqlServerMetaProcedure` 在这种情况下把 `ProcedureDef.body` 留 `null` 并保留目录行，**不用目录信息拼造定义**。
- **`CREATE LOGIN` 的引号地狱（2026-12-21 实测，改了三版才对）**：T-SQL 的 `CREATE LOGIN ... PASSWORD = '<字面量>'` 不接受 `?` 参数，想在 JDBC 里既绑参又不拼接口令就得用 `sp_executesql`。两个坑：① `sp_executesql` 的**第二参数必须是字符串常量**（`N'@name sysname, ...'` 参数声明），写 `N'...' + QUOTENAME(...)` 会报 `Incorrect syntax near '+'`；② 若把拼接写在**外层** `N'...'` 里，要同时处理 T-SQL 转义与 SQL 字符串转义两层引号，极易漏一层，报 `Unclosed quotation mark`。**可行形态**：把整段 T-SQL 作为 `@stmt` 的**参数**传入——`EXEC master.sys.sp_executesql @stmt = ?, @params = N'@name sysname, @password nvarchar(128)', @name = ?, @password = ?`，其中 `@stmt` 的内容是 `DECLARE @s nvarchar(max) = N'CREATE LOGIN ' + QUOTENAME(@name, N'[') + N' WITH PASSWORD = ' + QUOTENAME(@password, N'''''') + N';'; EXEC(@s);`。这样用户名与口令都走参数，口令最终由 `QUOTENAME(..., '''')` 转义成 T-SQL 字面量，Java 侧零拼接。
- 易踩坑：`sqlcmd` 的 `GO` 是批处理分隔符，JDBC 不识别；`CREATE PROCEDURE` 的 body 里出现独占一行的 `GO` 会被 `SqlServerMetaProcedure` 拒绝，而不是发出去等一个语法错误。
- 最近一次大任务结论：2026-12-21 补齐 user/procedure/permission/fk 四项，真实 SQL Server 2022 上 16/16、Skipped=0（Permission 7 / Procedure 5 / User 4）

- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
