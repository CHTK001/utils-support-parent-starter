# utils-support-valkey-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-valkey"]
  UP0["utils-support-redis"] --> CUR
  UP1["utils-support-datasource"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-redis-starter` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.chua:utils-support-datasource-starter` | provided |  |
| `io.lettuce:lettuce-core` | test |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-redis-starter`、`utils-support-datasource-starter`
- 外部基础 starter：无
- 第三方：`org.junit.jupiter:junit-jupiter`、`io.lettuce:lettuce-core`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
