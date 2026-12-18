# utils-support-middleware-parent · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-middleware-parent"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `io.nats:jnats` | compile |  |
| `org.apache.kafka:kafka-clients` | compile |  |
| `com.rabbitmq:amqp-client` | compile |  |
| `com.alibaba.csp:sentinel-core` | compile |  |
| `org.apache.tomcat.embed:tomcat-embed-core` | compile |  |
| `org.apache.tomcat.embed:tomcat-embed-jasper` | compile |  |
| `io.undertow:undertow-core` | compile |  |
| `io.undertow:undertow-servlet` | compile |  |
| `org.eclipse.jetty:jetty-server` | compile |  |
| `org.eclipse.jetty:jetty-util` | compile |  |
| `org.eclipse.jetty:jetty-io` | compile |  |
| `org.eclipse.jetty:jetty-http` | compile |  |
| `org.eclipse.jetty.ee10:jetty-ee10-servlet` | compile |  |
| `org.eclipse.jetty.ee10:jetty-ee10-webapp` | compile |  |
| `org.eclipse.jetty.http2:jetty-http2-server` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：无
- 外部基础 starter：无
- 第三方：`io.nats:jnats`、`org.apache.kafka:kafka-clients`、`com.rabbitmq:amqp-client`、`com.alibaba.csp:sentinel-core`、`org.apache.tomcat.embed:tomcat-embed-core`、`org.apache.tomcat.embed:tomcat-embed-jasper`、`io.undertow:undertow-core`、`io.undertow:undertow-servlet`、`org.eclipse.jetty:jetty-server`、`org.eclipse.jetty:jetty-util`、`org.eclipse.jetty:jetty-io`、`org.eclipse.jetty:jetty-http`、`org.eclipse.jetty.ee10:jetty-ee10-servlet`、`org.eclipse.jetty.ee10:jetty-ee10-webapp`、`org.eclipse.jetty.http2:jetty-http2-server`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
