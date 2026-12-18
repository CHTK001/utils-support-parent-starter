# utils-support-clickhouse-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-clickhouse"]
  UP0["utils-support-datasource"] --> CUR
  UP1["utils-support-datalake-sink"] --> CUR
  CUR --> DOWN0["engine-accept-runner"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-datasource-starter` | provided |  |
| `com.zaxxer:HikariCP` | compile |  |
| `io.projectreactor:reactor-core` | compile |  |
| `com.clickhouse:clickhouse-r2dbc` | runtime |  |
| `com.clickhouse:clickhouse-jdbc` | runtime |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.chua:utils-support-datalake-sink-starter` | provided |  |
| `com.h2database:h2` | test |  |

## 下游（同仓反向依赖本模块）

- `engine-accept-runner`

## 归类

- 同仓内部：`utils-support-datasource-starter`、`utils-support-datalake-sink-starter`
- 外部基础 starter：无
- 第三方：`com.zaxxer:HikariCP`、`io.projectreactor:reactor-core`、`com.clickhouse:clickhouse-r2dbc`、`com.clickhouse:clickhouse-jdbc`、`org.junit.jupiter:junit-jupiter`、`com.h2database:h2`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
