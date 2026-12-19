# utils-support-deeplearning-onnx-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-deeplearning-onnx"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-deeplearning"] --> CUR
  UP2["utils-support-image"] --> CUR
  CUR --> DOWN0["utils-support-ueba"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-deeplearning-starter` | compile |  |
| `ai.djl:api` | compile |  |
| `ai.djl.onnxruntime:onnxruntime-engine` | compile |  |
| `ai.djl.huggingface:tokenizers` | compile |  |
| `org.openpnp:opencv` | compile |  |
| `javax.annotation:javax.annotation-api` | compile |  |
| `com.chua:utils-support-image-starter` | provided |  |
| `org.junit.jupiter:junit-jupiter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-ueba-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-deeplearning-starter`、`utils-support-image-starter`
- 外部基础 starter：无
- 第三方：`ai.djl:api`、`ai.djl.onnxruntime:onnxruntime-engine`、`ai.djl.huggingface:tokenizers`、`org.openpnp:opencv`、`javax.annotation:javax.annotation-api`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
