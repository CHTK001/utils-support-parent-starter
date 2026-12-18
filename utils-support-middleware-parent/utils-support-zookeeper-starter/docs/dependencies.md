# utils-support-zookeeper-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-zookeeper"]
  UP0["utils-support-datasource"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `org.apache.curator:curator-framework` | compile |  |
| `org.apache.curator:curator-client` | compile |  |
| `org.yaml:snakeyaml` | compile |  |
| `com.chua:utils-support-datasource-starter` | compile |  |
| `org.apache.zookeeper:zookeeper` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `io.dropwizard.metrics:metrics-core` | test |  |
| `org.xerial.snappy:snappy-java` | test |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-datasource-starter`
- 外部基础 starter：无
- 第三方：`org.apache.curator:curator-framework`、`org.apache.curator:curator-client`、`org.yaml:snakeyaml`、`org.apache.zookeeper:zookeeper`、`org.junit.jupiter:junit-jupiter`、`io.dropwizard.metrics:metrics-core`、`org.xerial.snappy:snappy-java`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
