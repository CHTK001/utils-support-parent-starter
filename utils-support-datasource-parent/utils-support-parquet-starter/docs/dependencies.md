# utils-support-parquet-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-parquet"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-datasource"] --> CUR
  UP2["utils-support-datalake-sink"] --> CUR
  CUR --> DOWN0["engine-accept-runner"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-datasource-starter` | provided |  |
| `org.apache.parquet:parquet-avro` | compile |  |
| `org.apache.parquet:parquet-hadoop` | compile |  |
| `org.apache.parquet:parquet-common` | compile |  |
| `org.apache.parquet:parquet-column` | compile |  |
| `org.apache.hadoop:hadoop-client-api` | compile |  |
| `org.apache.hadoop:hadoop-client-runtime` | compile |  |
| `org.springframework:spring-context` | compile |  |
| `org.springframework:spring-jdbc` | compile |  |
| `org.springframework.boot:spring-boot-autoconfigure` | compile |  |
| `org.springframework.boot:spring-boot-jdbc` | compile |  |
| `javax.inject:javax.inject` | compile |  |
| `jakarta.annotation:jakarta.annotation-api` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `org.mockito:mockito-core` | test |  |
| `com.chua:utils-support-datalake-sink-starter` | provided |  |

## 下游（同仓反向依赖本模块）

- `engine-accept-runner`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datasource-starter`、`utils-support-datalake-sink-starter`
- 外部基础 starter：无
- 第三方：`org.apache.parquet:parquet-avro`、`org.apache.parquet:parquet-hadoop`、`org.apache.parquet:parquet-common`、`org.apache.parquet:parquet-column`、`org.apache.hadoop:hadoop-client-api`、`org.apache.hadoop:hadoop-client-runtime`、`org.springframework:spring-context`、`org.springframework:spring-jdbc`、`org.springframework.boot:spring-boot-autoconfigure`、`org.springframework.boot:spring-boot-jdbc`、`javax.inject:javax.inject`、`jakarta.annotation:jakarta.annotation-api`、`org.junit.jupiter:junit-jupiter`、`org.mockito:mockito-core`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
