# utils-support-datalake-sink-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-datalake-sink"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-kcp"] --> CUR
  UP2["utils-support-groovy"] --> CUR
  CUR --> DOWN0["utils-support-chronicle"]
  CUR --> DOWN1["utils-support-clickhouse"]
  CUR --> DOWN2["utils-support-datalake-sink-bacnet"]
  CUR --> DOWN3["utils-support-datalake-sink-dnp3"]
  CUR --> DOWN4["utils-support-datalake-sink-modbus"]
  CUR --> DOWN5["utils-support-datalake-sink-opcua"]
  CUR --> DOWN6["utils-support-datalake-sink-rfid"]
  CUR --> DOWN7["utils-support-datalake-sink-s7"]
  CUR --> DOWN8["utils-support-datalake"]
  CUR --> DOWN9["utils-support-datalake-subscribe"]
  CUR --> DOWN10["utils-support-datalake-webhook"]
  CUR --> DOWN11["utils-support-debezium"]
  CUR --> DOWN12["utils-support-duckdb"]
  CUR --> DOWN13["utils-support-elasticsearch"]
  CUR --> DOWN14["utils-support-greptimedb"]
  CUR --> DOWN15["utils-support-hbase"]
  CUR --> DOWN16["utils-support-influxdb"]
  CUR --> DOWN17["utils-support-mqtt"]
  CUR --> DOWN18["utils-support-nitrite"]
  CUR --> DOWN19["utils-support-parquet"]
  CUR --> DOWN20["utils-support-questdb"]
  CUR --> DOWN21["utils-support-redis"]
  CUR --> DOWN22["utils-support-solr"]
  CUR --> DOWN23["utils-support-travel"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-kcp-starter` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.h2database:h2` | test |  |
| `com.chua:utils-support-groovy-starter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-chronicle-starter`
- `utils-support-clickhouse-starter`
- `utils-support-datalake-sink-bacnet-starter`
- `utils-support-datalake-sink-dnp3-starter`
- `utils-support-datalake-sink-modbus-starter`
- `utils-support-datalake-sink-opcua-starter`
- `utils-support-datalake-sink-rfid-starter`
- `utils-support-datalake-sink-s7-starter`
- `utils-support-datalake-starter`
- `utils-support-datalake-subscribe-starter`
- `utils-support-datalake-webhook-starter`
- `utils-support-debezium-starter`
- `utils-support-duckdb-starter`
- `utils-support-elasticsearch-starter`
- `utils-support-greptimedb-starter`
- `utils-support-hbase-starter`
- `utils-support-influxdb-starter`
- `utils-support-mqtt-starter`
- `utils-support-nitrite-starter`
- `utils-support-parquet-starter`
- `utils-support-questdb-starter`
- `utils-support-redis-starter`
- `utils-support-solr-starter`
- `utils-support-travel-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-kcp-starter`、`utils-support-groovy-starter`
- 外部基础 starter：无
- 第三方：`org.junit.jupiter:junit-jupiter`、`com.h2database:h2`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
