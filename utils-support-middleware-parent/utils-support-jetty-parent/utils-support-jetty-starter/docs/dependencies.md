# utils-support-jetty-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-jetty"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-runtime-core"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-runtime-core` | compile |  |
| `org.eclipse.jetty:jetty-server` | compile |  |
| `org.eclipse.jetty.ee10:jetty-ee10-servlet` | compile |  |
| `org.eclipse.jetty.ee10:jetty-ee10-webapp` | compile |  |
| `org.eclipse.jetty.http2:jetty-http2-server` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-runtime-core`
- 外部基础 starter：无
- 第三方：`org.eclipse.jetty:jetty-server`、`org.eclipse.jetty.ee10:jetty-ee10-servlet`、`org.eclipse.jetty.ee10:jetty-ee10-webapp`、`org.eclipse.jetty.http2:jetty-http2-server`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
