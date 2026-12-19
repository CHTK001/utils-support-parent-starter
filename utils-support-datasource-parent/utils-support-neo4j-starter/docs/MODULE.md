模块：utils-support-neo4j-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-neo4j-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Neo4j图数据库ORM（utils-support-neo4j-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-neo4j-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.dialect.Dialect、com.chua.common.support.lang.datasource.engine.Engine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.dialect.Dialect（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.dialect.Dialect 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.dialect.Dialect | neo4j | com.chua.neo4j.support.dialect.Neo4jDialect | utils-support-neo4j-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.dialect.Dialect 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | neo4j | com.chua.neo4j.support.engine.Neo4jEngine | utils-support-neo4j-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | cypher | com.chua.neo4j.support.transfer.CypherTransferConnector | utils-support-neo4j-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector 索引登记；`CypherTransferConnectorTest` 15/15（SELECT/INSERT/UPDATE/DELETE 双向 + 投影函数/toLower 等与 COUNT/SUM/AVG/MIN/MAX 聚合、GROUP BY/HAVING 双向 + WHERE 函数双向回映；未知函数与 GROUP BY 不在投影中的查询显式拒绝） |

## 4. 任务：已完成

- ~~SQL ↔ Cypher 转换器（含引擎 WHERE 渲染收口）~~（2026-12-18，证据：`CypherTransferConnectorTest` 14/14；`Neo4jEngine.buildCypherWhere` 改为委托 `CypherTransferConnector#filter`，删除引擎内手写条件拼装与 `likeToRegex`）
- ~~函数与聚合：投影函数/别名 + GROUP BY / HAVING 经 WITH…WHERE…RETURN 渲染，HAVING 用别名改写；WHERE 标量函数正向 toLower 等、反向 `sqlFunction` 回映成 lower/length 等~~（2026-12-18，证据：`whereFunctionIsMappedToCypher`/`whereFunctionRoundTripsBackToSql`/`aggregateProjectionGroupByHavingRender`/`unknownFunctionIsRejected`/`groupByExpressionMustAppearInProjection`）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：Neo4jDialect、Neo4jEngine
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
