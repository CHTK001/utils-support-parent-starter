# utils-support-runtime-agent · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-runtime-agent"]
  UP0["utils-support-runtime-spy"] --> CUR
  UP1["utils-support-runtime-apm"] --> CUR
  CUR --> DOWN0["utils-support-runtime"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-runtime-spy` | compile |  |
| `com.chua:utils-support-runtime-apm` | compile |  |
| `org.xerial:sqlite-jdbc` | runtime |  |
| `com.google.guava:guava` | runtime |  |
| `com.fasterxml.jackson.core:jackson-databind` | runtime |  |
| `com.fasterxml.jackson.datatype:jackson-datatype-jsr310` | runtime |  |

## 下游（同仓反向依赖本模块）

- `utils-support-runtime-starter`

## 归类

- 同仓内部：`utils-support-runtime-spy`、`utils-support-runtime-apm`
- 外部基础 starter：无
- 第三方：`org.xerial:sqlite-jdbc`、`com.google.guava:guava`、`com.fasterxml.jackson.core:jackson-databind`、`com.fasterxml.jackson.datatype:jackson-datatype-jsr310`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
