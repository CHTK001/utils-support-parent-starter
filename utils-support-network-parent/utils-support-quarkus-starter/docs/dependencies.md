# utils-support-quarkus-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-quarkus"]
  UP0["utils-support-common"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `io.vertx:vertx-core` | compile |  |
| `io.vertx:vertx-web` | compile |  |
| `jakarta.inject:jakarta.inject-api` | provided |  |
| `jakarta.enterprise:jakarta.enterprise.cdi-api` | provided |  |
| `jakarta.ws.rs:jakarta.ws.rs-api` | provided |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`io.vertx:vertx-core`、`io.vertx:vertx-web`、`jakarta.inject:jakarta.inject-api`、`jakarta.enterprise:jakarta.enterprise.cdi-api`、`jakarta.ws.rs:jakarta.ws.rs-api`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
