# utils-support-travel-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-travel"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-datalake-sink"] --> CUR
  UP2["utils-support-h2"] --> CUR
  CUR --> DOWN0["utils-support-redis"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-datalake-sink-starter` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.h2database:h2` | test |  |
| `com.chua:utils-support-h2-starter` | test |  |
| `com.zaxxer:HikariCP` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-redis-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datalake-sink-starter`、`utils-support-h2-starter`
- 外部基础 starter：无
- 第三方：`org.junit.jupiter:junit-jupiter`、`com.h2database:h2`、`com.zaxxer:HikariCP`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
