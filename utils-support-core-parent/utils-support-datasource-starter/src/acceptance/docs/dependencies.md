# engine-accept-runner · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["engine-accept-runner"]
  UP0["utils-support-datasource"] --> CUR
  UP1["utils-support-h2"] --> CUR
  UP2["utils-support-sqlite"] --> CUR
  UP3["utils-support-duckdb"] --> CUR
  UP4["utils-support-parquet"] --> CUR
  UP5["utils-support-lucene"] --> CUR
  UP6["utils-support-rocksdb"] --> CUR
  UP7["utils-support-nitrite"] --> CUR
  UP8["utils-support-tablesaw"] --> CUR
  UP9["utils-support-mysql"] --> CUR
  UP10["utils-support-postgresql"] --> CUR
  UP11["utils-support-redis"] --> CUR
  UP12["utils-support-prometheus"] --> CUR
  UP13["utils-support-elasticsearch"] --> CUR
  UP14["utils-support-neo4j"] --> CUR
  UP15["utils-support-solr"] --> CUR
  UP16["utils-support-hbase"] --> CUR
  UP17["utils-support-influxdb"] --> CUR
  UP18["utils-support-questdb"] --> CUR
  UP19["utils-support-clickhouse"] --> CUR
  UP20["utils-support-greptimedb"] --> CUR
  UP21["utils-support-oracle"] --> CUR
  UP22["utils-support-sqlserver"] --> CUR
  UP23["utils-support-chronicle"] --> CUR
  UP24["utils-support-datalake-query"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-datasource-starter` | compile |  |
| `com.chua:utils-support-h2-starter` | compile |  |
| `com.chua:utils-support-sqlite-starter` | compile |  |
| `com.chua:utils-support-duckdb-starter` | compile |  |
| `com.chua:utils-support-parquet-starter` | compile |  |
| `com.chua:utils-support-lucene-starter` | compile |  |
| `com.chua:utils-support-rocksdb-starter` | compile |  |
| `com.chua:utils-support-nitrite-starter` | compile |  |
| `com.chua:utils-support-tablesaw-starter` | compile |  |
| `com.chua:utils-support-mysql-starter` | compile |  |
| `com.chua:utils-support-postgresql-starter` | compile |  |
| `com.chua:utils-support-redis-starter` | compile |  |
| `com.chua:utils-support-prometheus-starter` | compile |  |
| `com.chua:utils-support-elasticsearch-starter` | compile |  |
| `com.chua:utils-support-neo4j-starter` | compile |  |
| `com.chua:utils-support-solr-starter` | compile |  |
| `com.chua:utils-support-hbase-starter` | compile |  |
| `com.chua:utils-support-influxdb-starter` | compile |  |
| `com.chua:utils-support-questdb-starter` | compile |  |
| `com.chua:utils-support-clickhouse-starter` | compile |  |
| `com.chua:utils-support-greptimedb-starter` | compile |  |
| `com.chua:utils-support-oracle-starter` | compile |  |
| `com.chua:utils-support-sqlserver-starter` | compile |  |
| `com.chua:utils-support-chronicle-starter` | compile |  |
| `io.lettuce:lettuce-core` | compile |  |
| `com.chua:spring-support-redis-starter` | compile |  |
| `com.chua:spring-api-support-common-monitor-starter` | compile |  |
| `com.chua:utils-support-datalake-query-starter` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-datasource-starter`、`utils-support-h2-starter`、`utils-support-sqlite-starter`、`utils-support-duckdb-starter`、`utils-support-parquet-starter`、`utils-support-lucene-starter`、`utils-support-rocksdb-starter`、`utils-support-nitrite-starter`、`utils-support-tablesaw-starter`、`utils-support-mysql-starter`、`utils-support-postgresql-starter`、`utils-support-redis-starter`、`utils-support-prometheus-starter`、`utils-support-elasticsearch-starter`、`utils-support-neo4j-starter`、`utils-support-solr-starter`、`utils-support-hbase-starter`、`utils-support-influxdb-starter`、`utils-support-questdb-starter`、`utils-support-clickhouse-starter`、`utils-support-greptimedb-starter`、`utils-support-oracle-starter`、`utils-support-sqlserver-starter`、`utils-support-chronicle-starter`、`utils-support-datalake-query-starter`
- 外部基础 starter：`spring-support-redis-starter`、`spring-api-support-common-monitor-starter`
- 第三方：`io.lettuce:lettuce-core`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
