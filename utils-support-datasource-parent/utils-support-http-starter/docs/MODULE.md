模块：utils-support-http-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-http-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：HTTP 数据源适配模块：`HttpEngine` 门面 + `java.sql.Driver` 适配，内部用自研 SQL-over-HTTP 协议实现 ORM 语义。
- 依赖方向：上游（本模块依赖 `utils-support-common-starter` 契约、`utils-support-datasource-starter` 的 `AbstractEngine` 基类（provided））；下游（宿主装配后经 `Engine.create("http")` 或 `DriverManager` 使用）。
- 边界：归属本模块的是 HTTP 传输、采集、响应解析、参数解析与格式转换；不归属任何具体业务表规则、渠道规则或上层业务持久化（见规则.md R1/R2）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` 登记 `http`；JDBC 入口 `META-INF/services/java.sql.Driver` 登记 `HttpDriver`。
- 协作契约（与相邻模块）：复用 `Engine`/`SqlExecutor`/`Dialect` 契约；对端 SQL-over-HTTP 网关由本模块定义信封，服务端参考实现在测试网关。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 待扫描填充 | 未实测 | 待实现完成后按门户测试与探针证据回填 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 待扫描填充 | - | - | utils-support-http-starter | 未实测 | 待实现完成后扫 SPI 索引回填 |

## 4. 任务：已完成

- ~~P3C 逐文件深度审查修复 http-starter 大括号与反射门户~~（2026-12-15，证据：HttpDataConverter 25 处、HttpDataParamterParser/HttpDataParser 各 1 处单语句补大括号，字段 `setAccessible(true)` 改 `ReflectUtils.setAccessibleAccessible`，编码 BOM=0/UTF8=OK/FFFD=0；待模块编译输出回填）

## 5. 任务：进行中

- 新增 HTTP driver 全功能实现（2026-12-15 开始，阻塞/下一步：实现 `HttpEngine + HttpDataCollector + HttpDataTransfer + HttpDataParser + HttpDataParamterParser + HttpDataConverter + HttpDriver`，并用同一套 MySQL 官方风格电池对照 `JdbcEngine/HttpEngine/FileEngine`）

## 6. 任务：未完成

- 功能矩阵与 SPI 矩阵待实现后回填（原因：模块新建；前置：五层实现与门户测试落盘后逐行填依据）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：
- 当前有效口径：
- 易踩坑：
- 最近一次大任务结论：
