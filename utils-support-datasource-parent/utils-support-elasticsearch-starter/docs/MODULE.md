模块：utils-support-elasticsearch-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-elasticsearch-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Elasticsearch搜索引擎ORM（utils-support-elasticsearch-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-elasticsearch-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.dialect.Dialect、com.chua.common.support.lang.datasource.engine.Engine、com.chua.common.support.lang.datasource.meta.SearchEngine、com.chua.datalake.support.spi.sink.DataSink、com.chua.datasource.support.middleware.MiddlewareClientProvider；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.dialect.Dialect（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.dialect.Dialect 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.datasource.meta.SearchEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.sink.DataSink（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.dialect.Dialect | elasticsearch | com.chua.elasticsearch.support.dialect.ElasticsearchDialect | utils-support-elasticsearch-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.dialect.Dialect 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.Engine | elasticsearch | com.chua.elasticsearch.support.engine.ElasticsearchEngine | utils-support-elasticsearch-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | es | com.chua.elasticsearch.support.transfer.ElasticsearchTransferConnector | utils-support-elasticsearch-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector 索引登记；`ElasticsearchTransferConnectorTest` 12/12（DSL/bulk/update-by-query/delete-by-query 双向 + COUNT/SUM/AVG/MIN/MAX 聚合 aggs 与 GROUP BY terms 分桶双向 + `toQuery(BTreeNode)` 强类型 SDK 适配；HAVING 与标量函数显式拒绝） |
| com.chua.common.support.lang.datasource.meta.SearchEngine | elasticsearch | com.chua.elasticsearch.support.meta.EsSearchEngineImpl | utils-support-elasticsearch-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.meta.SearchEngine 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | elasticsearch | com.chua.elasticsearch.support.sink.ElasticsearchSink | utils-support-elasticsearch-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | elasticsearch | com.chua.elasticsearch.support.spi.ElasticsearchClientProvider | utils-support-elasticsearch-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~SQL ↔ Elasticsearch Query DSL 转换器（搜索体 / bulk NDJSON / update-by-query / delete-by-query，双向）~~（2026-12-18，证据：`ElasticsearchTransferConnectorTest` 12/12；引擎仍用强类型构造器，未改为 JSON 往返，原因见 §7）
- ~~聚合投影：COUNT/SUM/AVG/MIN/MAX → value_count/sum/avg/min/max aggs，GROUP BY 多列 → 嵌套 terms，分桶排序挂到对应分组列/最内层，无 LIMIT 用 terms.size=1000 作哨兵~~（2026-12-18，证据：`countGroupByRendersAggsAndRoundTrips`/`multiColumnGroupByNestsTermsAndRoundTrips`/`aggregateHavingIsRejected`）
- ~~ElasticsearchEngine 条件查询复用转换门户：Condition → SqlConditions.toTree → ElasticsearchTransferConnector.toQuery；删除 Engine 内重复的 buildConditionQuery/buildInQuery/buildNotInQuery/LIKE 规则~~（2026-12-21，证据：`ElasticsearchTransferConnectorTest` 12/12、`EsSearchEngineTest` 2/2、`ElasticsearchSinkTest` 4/4、模块全量测试 18/18；`rg buildConditionQuery|buildInQuery|buildNotInQuery|likeToWildcard` 在 Engine 中 0 命中）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：datalake Sink 契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ElasticsearchClientProvider、ElasticsearchDialect、ElasticsearchEngine、ElasticsearchSink、EsSearchEngineImpl
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 4 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
 - 最近一次大任务结论：2026-12-21 ElasticsearchEngine 条件转换已收口到 `ElasticsearchTransferConnector`；Engine 只负责客户端搜索/排序/分页装配，转换器统一负责 Condition AST → ES 语义与 SDK Query 适配；模块测试 18/18。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
