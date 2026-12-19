# utils-support-datasource-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-datasource"]
  UP0["utils-support-common"] --> CUR
  CUR --> DOWN0["engine-accept-runner"]
  CUR --> DOWN1["utils-support-apollo"]
  CUR --> DOWN2["utils-support-calcite"]
  CUR --> DOWN3["utils-support-clickhouse"]
  CUR --> DOWN4["utils-support-datasearch"]
  CUR --> DOWN5["utils-support-dbf"]
  CUR --> DOWN6["utils-support-debezium"]
  CUR --> DOWN7["utils-support-duckdb"]
  CUR --> DOWN8["utils-support-elasticsearch"]
  CUR --> DOWN9["utils-support-greptimedb"]
  CUR --> DOWN10["utils-support-h2"]
  CUR --> DOWN11["utils-support-hbase"]
  CUR --> DOWN12["utils-support-hibernate"]
  CUR --> DOWN13["utils-support-http"]
  CUR --> DOWN14["utils-support-influxdb"]
  CUR --> DOWN15["utils-support-kafka"]
  CUR --> DOWN16["utils-support-lucene"]
  CUR --> DOWN17["utils-support-meilisearch"]
  CUR --> DOWN18["utils-support-mongodb"]
  CUR --> DOWN19["utils-support-mysql"]
  CUR --> DOWN20["utils-support-nacos"]
  CUR --> DOWN21["utils-support-nats"]
  CUR --> DOWN22["utils-support-neo4j"]
  CUR --> DOWN23["utils-support-nitrite"]
  CUR --> DOWN24["utils-support-opensearch"]
  CUR --> DOWN25["utils-support-opentelemetry"]
  CUR --> DOWN26["utils-support-oracle"]
  CUR --> DOWN27["utils-support-parquet"]
  CUR --> DOWN28["utils-support-postgresql"]
  CUR --> DOWN29["utils-support-prometheus"]
  CUR --> DOWN30["utils-support-qdrant"]
  CUR --> DOWN31["utils-support-questdb"]
  CUR --> DOWN32["utils-support-redis"]
  CUR --> DOWN33["utils-support-rocksdb"]
  CUR --> DOWN34["utils-support-shardingv5"]
  CUR --> DOWN35["utils-support-solr"]
  CUR --> DOWN36["utils-support-sonnetdb"]
  CUR --> DOWN37["utils-support-sqlite"]
  CUR --> DOWN38["utils-support-sqlserver"]
  CUR --> DOWN39["utils-support-symmetric"]
  CUR --> DOWN40["utils-support-tdengine"]
  CUR --> DOWN41["utils-support-valkey"]
  CUR --> DOWN42["utils-support-vector"]
  CUR --> DOWN43["utils-support-weaviate"]
  CUR --> DOWN44["utils-support-zookeeper"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `io.projectreactor:reactor-core` | compile |  |
| `io.r2dbc:r2dbc-spi` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.h2database:h2` | test |  |
| `com.zaxxer:HikariCP` | test |  |
| `com.mysql:mysql-connector-j` | test |  |
| `org.postgresql:postgresql` | test |  |
| `org.xerial:sqlite-jdbc` | test |  |
| `com.baomidou:mybatis-plus-annotation` | test |  |
| `org.mybatis:mybatis` | test |  |

## 下游（同仓反向依赖本模块）

- `engine-accept-runner`
- `utils-support-apollo-starter`
- `utils-support-calcite-starter`
- `utils-support-clickhouse-starter`
- `utils-support-datasearch-starter`
- `utils-support-dbf-starter`
- `utils-support-debezium-starter`
- `utils-support-duckdb-starter`
- `utils-support-elasticsearch-starter`
- `utils-support-greptimedb-starter`
- `utils-support-h2-starter`
- `utils-support-hbase-starter`
- `utils-support-hibernate-starter`
- `utils-support-http-starter`
- `utils-support-influxdb-starter`
- `utils-support-kafka-starter`
- `utils-support-lucene-starter`
- `utils-support-meilisearch-starter`
- `utils-support-mongodb-starter`
- `utils-support-mysql-starter`
- `utils-support-nacos-starter`
- `utils-support-nats-starter`
- `utils-support-neo4j-starter`
- `utils-support-nitrite-starter`
- `utils-support-opensearch-starter`
- `utils-support-opentelemetry-starter`
- `utils-support-oracle-starter`
- `utils-support-parquet-starter`
- `utils-support-postgresql-starter`
- `utils-support-prometheus-starter`
- `utils-support-qdrant-starter`
- `utils-support-questdb-starter`
- `utils-support-redis-starter`
- `utils-support-rocksdb-starter`
- `utils-support-shardingv5-starter`
- `utils-support-solr-starter`
- `utils-support-sonnetdb-starter`
- `utils-support-sqlite-starter`
- `utils-support-sqlserver-starter`
- `utils-support-symmetric-starter`
- `utils-support-tdengine-starter`
- `utils-support-valkey-starter`
- `utils-support-vector-starter`
- `utils-support-weaviate-starter`
- `utils-support-zookeeper-starter`

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`io.projectreactor:reactor-core`、`io.r2dbc:r2dbc-spi`、`org.junit.jupiter:junit-jupiter`、`com.h2database:h2`、`com.zaxxer:HikariCP`、`com.mysql:mysql-connector-j`、`org.postgresql:postgresql`、`org.xerial:sqlite-jdbc`、`com.baomidou:mybatis-plus-annotation`、`org.mybatis:mybatis`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
