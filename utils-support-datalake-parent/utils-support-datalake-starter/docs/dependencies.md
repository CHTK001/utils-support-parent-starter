# utils-support-datalake-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-datalake"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-datalake-sink"] --> CUR
  UP2["utils-support-datalake-subscribe"] --> CUR
  UP3["utils-support-datasync"] --> CUR
  UP4["utils-support-datasync-agent"] --> CUR
  UP5["utils-support-chronicle"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-datalake-sink-starter` | compile |  |
| `com.chua:utils-support-datalake-subscribe-starter` | compile |  |
| `com.chua:utils-support-datasync-starter` | compile |  |
| `com.chua:utils-support-datasync-agent-starter` | compile |  |
| `com.chua:utils-support-chronicle-starter` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datalake-sink-starter`、`utils-support-datalake-subscribe-starter`、`utils-support-datasync-starter`、`utils-support-datasync-agent-starter`、`utils-support-chronicle-starter`
- 外部基础 starter：无
- 第三方：无

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
