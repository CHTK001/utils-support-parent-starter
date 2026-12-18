# utils-support-trace-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-trace"]
  UP0["utils-support-common"] --> CUR
  CUR --> DOWN0["utils-support-runtime-apm"]
  CUR --> DOWN1["utils-support-runtime-protocol"]
  CUR --> DOWN2["utils-support-runtime-spy"]
  CUR --> DOWN3["utils-support-trace-arthas"]
  CUR --> DOWN4["utils-support-trace-mdc"]
  CUR --> DOWN5["utils-support-trace-opentelemetry"]
  CUR --> DOWN6["utils-support-trace-parent"]
  CUR --> DOWN7["utils-support-trace-query"]
  CUR --> DOWN8["utils-support-trace-skywalking"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `org.slf4j:slf4j-api` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-runtime-apm`
- `utils-support-runtime-protocol`
- `utils-support-runtime-spy`
- `utils-support-trace-arthas-starter`
- `utils-support-trace-mdc-starter`
- `utils-support-trace-opentelemetry-starter`
- `utils-support-trace-parent`
- `utils-support-trace-query-starter`
- `utils-support-trace-skywalking-starter`

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`org.slf4j:slf4j-api`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
