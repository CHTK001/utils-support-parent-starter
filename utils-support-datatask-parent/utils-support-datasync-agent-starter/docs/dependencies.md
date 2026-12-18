# utils-support-datasync-agent-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-datasync-agent"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-chronicle"] --> CUR
  CUR --> DOWN0["utils-support-datalake"]
  CUR --> DOWN1["utils-support-datasync"]
  CUR --> DOWN2["utils-support-elasticsearch"]
  CUR --> DOWN3["utils-support-lucene"]
  CUR --> DOWN4["utils-support-metrics"]
  CUR --> DOWN5["utils-support-network"]
  CUR --> DOWN6["utils-support-rsocket"]
  CUR --> DOWN7["utils-support-socketio"]
  CUR --> DOWN8["utils-support-solr"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.zaxxer:HikariCP` | compile |  |
| `com.chua:utils-support-chronicle-starter` | compile |  |
| `com.fasterxml.jackson.core:jackson-databind` | compile |  |

## 下游（同仓反向依赖本模块）

- `utils-support-datalake-starter`
- `utils-support-datasync-starter`
- `utils-support-elasticsearch-starter`
- `utils-support-lucene-starter`
- `utils-support-metrics-starter`
- `utils-support-network-starter`
- `utils-support-rsocket-starter`
- `utils-support-socketio-starter`
- `utils-support-solr-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-chronicle-starter`
- 外部基础 starter：无
- 第三方：`com.zaxxer:HikariCP`、`com.fasterxml.jackson.core:jackson-databind`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
