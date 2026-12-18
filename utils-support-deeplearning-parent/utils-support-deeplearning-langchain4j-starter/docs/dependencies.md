# utils-support-deeplearning-langchain4j-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-deeplearning-langchain4j"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-openai"] --> CUR
  UP2["utils-support-deeplearning-agentscope"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `dev.langchain4j:langchain4j-core` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.chua:utils-support-openai-starter` | test |  |
| `com.chua:utils-support-deeplearning-agentscope-starter` | test |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-openai-starter`、`utils-support-deeplearning-agentscope-starter`
- 外部基础 starter：无
- 第三方：`dev.langchain4j:langchain4j-core`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
