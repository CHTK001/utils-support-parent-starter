# utils-support-datalake-sink-opcua-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-datalake-sink-opcua"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-datalake-sink"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `org.eclipse.milo:sdk-client` | compile |  |
| `com.chua:utils-support-datalake-sink-starter` | provided |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `org.eclipse.milo:sdk-server` | test |  |
| `javax.xml.bind:jaxb-api` | test |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datalake-sink-starter`
- 外部基础 starter：无
- 第三方：`org.eclipse.milo:sdk-client`、`org.junit.jupiter:junit-jupiter`、`org.eclipse.milo:sdk-server`、`javax.xml.bind:jaxb-api`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
