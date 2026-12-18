模块：utils-support-datasource-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：鏁版嵁婧愭ā鍧楃埗妯″潡锛欽DBC銆佽繛鎺ユ睜銆佸鏁版嵁婧愮瓑（utils-support-datasource-parent，utils-support-parent-starter/utils-support-datasource-parent）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-sqlite-starter | 支持 | 构建清单 modules/workspaces：utils-support-sqlite-starter |
| 聚合子模块 utils-support-calcite-starter | 支持 | 构建清单 modules/workspaces：utils-support-calcite-starter |
| 聚合子模块 utils-support-shardingv5-starter | 支持 | 构建清单 modules/workspaces：utils-support-shardingv5-starter |
| 聚合子模块 utils-support-hibernate-starter | 支持 | 构建清单 modules/workspaces：utils-support-hibernate-starter |
| 聚合子模块 utils-support-neo4j-starter | 支持 | 构建清单 modules/workspaces：utils-support-neo4j-starter |
| 聚合子模块 utils-support-lucene-starter | 支持 | 构建清单 modules/workspaces：utils-support-lucene-starter |
| 聚合子模块 utils-support-parquet-starter | 支持 | 构建清单 modules/workspaces：utils-support-parquet-starter |
| 聚合子模块 utils-support-oracle-starter | 支持 | 构建清单 modules/workspaces：utils-support-oracle-starter |
| 聚合子模块 utils-support-milvus-starter | 支持 | 构建清单 modules/workspaces：utils-support-milvus-starter |
| 聚合子模块 utils-support-jvector-starter | 支持 | 构建清单 modules/workspaces：utils-support-jvector-starter |
| 聚合子模块 utils-support-zvec-starter | 支持 | 构建清单 modules/workspaces：utils-support-zvec-starter |
| 聚合子模块 utils-support-influxdb-starter | 支持 | 构建清单 modules/workspaces：utils-support-influxdb-starter |
| 聚合子模块 utils-support-questdb-starter | 支持 | 构建清单 modules/workspaces：utils-support-questdb-starter |
| 聚合子模块 utils-support-greptimedb-starter | 支持 | 构建清单 modules/workspaces：utils-support-greptimedb-starter |
| 聚合子模块 utils-support-hbase-starter | 支持 | 构建清单 modules/workspaces：utils-support-hbase-starter |
| 聚合子模块 utils-support-elasticsearch-starter | 支持 | 构建清单 modules/workspaces：utils-support-elasticsearch-starter |
| 聚合子模块 utils-support-duckdb-starter | 支持 | 构建清单 modules/workspaces：utils-support-duckdb-starter |
| 聚合子模块 utils-support-mysql-starter | 支持 | 构建清单 modules/workspaces：utils-support-mysql-starter |
| 聚合子模块 utils-support-postgresql-starter | 支持 | 构建清单 modules/workspaces：utils-support-postgresql-starter |
| 聚合子模块 utils-support-sqlserver-starter | 支持 | 构建清单 modules/workspaces：utils-support-sqlserver-starter |
| 聚合子模块 utils-support-clickhouse-starter | 支持 | 构建清单 modules/workspaces：utils-support-clickhouse-starter |
| 聚合子模块 utils-support-tablesaw-starter | 支持 | 构建清单 modules/workspaces：utils-support-tablesaw-starter |
| 聚合子模块 utils-support-solr-starter | 支持 | 构建清单 modules/workspaces：utils-support-solr-starter |
| 聚合子模块 utils-support-debezium-starter | 支持 | 构建清单 modules/workspaces：utils-support-debezium-starter |
| 聚合子模块 utils-support-nitrite-starter | 支持 | 构建清单 modules/workspaces：utils-support-nitrite-starter |
| 聚合子模块 utils-support-vector-starter | 支持 | 构建清单 modules/workspaces：utils-support-vector-starter |
| 聚合子模块 utils-support-h2-starter | 支持 | 构建清单 modules/workspaces：utils-support-h2-starter |
| 聚合子模块 utils-support-rocksdb-starter | 支持 | 构建清单 modules/workspaces：utils-support-rocksdb-starter |
| 聚合子模块 utils-support-tdengine-starter | 支持 | 构建清单 modules/workspaces：utils-support-tdengine-starter |
| 聚合子模块 utils-support-meilisearch-starter | 支持 | 构建清单 modules/workspaces：utils-support-meilisearch-starter |
| 聚合子模块 utils-support-opensearch-starter | 支持 | 构建清单 modules/workspaces：utils-support-opensearch-starter |
| 聚合子模块 utils-support-qdrant-starter | 支持 | 构建清单 modules/workspaces：utils-support-qdrant-starter |
| 聚合子模块 utils-support-weaviate-starter | 支持 | 构建清单 modules/workspaces：utils-support-weaviate-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-datasource-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~接纳能力归位模块（symmetric）~~（2026-12-17，证据：登记进 `<modules>` 且 `mvn -o -q compile` EXIT=0；与 debezium 同属 CDC 源）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
