# utils-support-oracle-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-oracle"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-datasource"] --> CUR
  CUR --> DOWN0["engine-accept-runner"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-datasource-starter` | provided |  |
| `com.zaxxer:HikariCP` | compile |  |
| `io.projectreactor:reactor-core` | compile |  |
| `com.oracle.database.jdbc:ojdbc11` | compile |  |
| `com.oracle.database.r2dbc:oracle-r2dbc` | runtime |  |

## 下游（同仓反向依赖本模块）

- `engine-accept-runner`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datasource-starter`
- 外部基础 starter：无
- 第三方：`com.zaxxer:HikariCP`、`io.projectreactor:reactor-core`、`com.oracle.database.jdbc:ojdbc11`、`com.oracle.database.r2dbc:oracle-r2dbc`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
