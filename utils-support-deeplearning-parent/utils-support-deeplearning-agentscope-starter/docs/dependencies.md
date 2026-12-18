# utils-support-deeplearning-agentscope-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-deeplearning-agentscope"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-openai"] --> CUR
  CUR --> DOWN0["utils-support-deeplearning-langchain4j"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `io.agentscope:agentscope-harness` | compile |  |
| `com.openai:openai-java-core` | compile |  |
| `com.openai:openai-java-client-okhttp` | compile |  |
| `com.chua:utils-support-common-starter` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `com.chua:utils-support-openai-starter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-deeplearning-langchain4j-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-openai-starter`
- 外部基础 starter：无
- 第三方：`io.agentscope:agentscope-harness`、`com.openai:openai-java-core`、`com.openai:openai-java-client-okhttp`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
