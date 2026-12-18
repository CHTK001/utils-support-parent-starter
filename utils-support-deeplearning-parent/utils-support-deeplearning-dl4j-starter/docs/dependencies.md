# utils-support-deeplearning-dl4j-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-deeplearning-dl4j"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-deeplearning"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-deeplearning-starter` | compile |  |
| `org.nd4j:${nd4j.backend}` | compile |  |
| `org.datavec:datavec-api` | compile |  |
| `org.datavec:datavec-data-image` | compile |  |
| `org.datavec:datavec-local` | compile |  |
| `org.deeplearning4j:deeplearning4j-core` | compile |  |
| `org.deeplearning4j:deeplearning4j-zoo` | compile |  |
| `org.deeplearning4j:deeplearning4j-parallel-wrapper` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-deeplearning-starter`
- 外部基础 starter：无
- 第三方：`org.nd4j:${nd4j.backend}`、`org.datavec:datavec-api`、`org.datavec:datavec-data-image`、`org.datavec:datavec-local`、`org.deeplearning4j:deeplearning4j-core`、`org.deeplearning4j:deeplearning4j-zoo`、`org.deeplearning4j:deeplearning4j-parallel-wrapper`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
