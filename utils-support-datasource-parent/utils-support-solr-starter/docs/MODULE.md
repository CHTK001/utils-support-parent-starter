模块：utils-support-solr-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-solr-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：Solr搜索引擎ORM（utils-support-solr-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-solr-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口登记（DDL、Engine、谓词转换、SearchEngine、DataSink）
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.ddl.DslManager、com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.transfer.SqlTransferConnector、com.chua.common.support.lang.datasource.meta.SearchEngine、com.chua.datalake.support.spi.sink.DataSink；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.ddl.DslManager（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DslManager 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.SearchEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.sink.DataSink（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.ddl.DslManager | solr | com.chua.solr.support.ddl.SolrDdlManager | utils-support-solr-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.ddl.DslManager 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | solr | com.chua.solr.support.engine.SolrEngine | utils-support-solr-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | solr | com.chua.solr.support.transfer.SolrTransferConnector | utils-support-solr-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector 索引登记；`translatePredicate(BTreeNode)` 供 Engine wrapper 复用；`SolrTransferConnectorTest` 8/8，空 IN 恒假、空 NOT IN 恒真；GroupBy 条件 AST 化，JSON Facet 装配保留 |
| com.chua.common.support.lang.datasource.meta.SearchEngine | solr | com.chua.solr.support.meta.SolrSearchEngine | utils-support-solr-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | solr | com.chua.solr.support.sink.SolrSink | utils-support-solr-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~SQL ↔ Solr 转换器（检索参数串 + 更新 JSON，双向）与引擎 q 渲染收口~~（2026-12-18，证据：`SolrTransferConnectorTest` 6/6；`SolrEngine.buildSolrQuery` 委托 `SolrTransferConnector#filter`，删除引擎内 `buildConditionQuery`）
- ~~Solr GroupBy 条件 AST 化与普通查询问号参数安全绑定~~（2026-12-21，证据：`SolrTransferConnectorTest` 8/8；GroupBy 条件经 `Condition` + `SqlConditions` + `translatePredicate`，普通 WHERE 参数交给 common `SqlConditions.parse` 按序绑定，JSON Facet 装配保留；Solr 全模块 16/16，clean compile EXIT=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：datalake Sink 契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SolrDdlManager、SolrEngine、SolrSearchEngine、SolrSink
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 4 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-21 Solr GroupBy 条件经 Condition AST 与 `SqlTransferConnector.translatePredicate` 渲染，普通查询的 `?` 占位符由 common `SqlConditions.parse` 按序绑定并检查参数数量；Solr starter 全量 16/16，`SolrTransferConnectorTest` 8/8，未连接真实 Solr 服务。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
