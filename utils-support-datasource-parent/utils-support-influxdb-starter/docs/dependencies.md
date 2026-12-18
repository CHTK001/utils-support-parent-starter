# utils-support-influxdb-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-influxdb"]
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
| `com.chua:utils-support-datalake-sink-starter` | provided |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `org.influxdb:influxdb-java` | compile |  |
| `com.squareup.retrofit2:retrofit` | compile |  |
| `com.squareup.okhttp3:okhttp-jvm` | compile |  |

## 下游（同仓反向依赖本模块）

- `engine-accept-runner`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datasource-starter`、`utils-support-datalake-sink-starter`
- 外部基础 starter：无
- 第三方：`org.junit.jupiter:junit-jupiter`、`org.influxdb:influxdb-java`、`com.squareup.retrofit2:retrofit`、`com.squareup.okhttp3:okhttp-jvm`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
