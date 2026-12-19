# utils-support-deeplearning-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-deeplearning"]
  UP0["utils-support-common"] --> CUR
  CUR --> DOWN0["utils-support-deeplearning-3d"]
  CUR --> DOWN1["utils-support-deeplearning-dl4j"]
  CUR --> DOWN2["utils-support-deeplearning-jitllm"]
  CUR --> DOWN3["utils-support-deeplearning-mxnet"]
  CUR --> DOWN4["utils-support-deeplearning-onnx"]
  CUR --> DOWN5["utils-support-deeplearning-opencv"]
  CUR --> DOWN6["utils-support-deeplearning-paddle"]
  CUR --> DOWN7["utils-support-deeplearning-pytorch"]
  CUR --> DOWN8["utils-support-deeplearning-safetensors"]
  CUR --> DOWN9["utils-support-deeplearning-sherpa"]
  CUR --> DOWN10["utils-support-deeplearning-tensorflow"]
  CUR --> DOWN11["utils-support-deeplearning-wevisone"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `org.openpnp:opencv` | compile |  |
| `ai.djl.onnxruntime:onnxruntime-engine` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-deeplearning-3d-starter`
- `utils-support-deeplearning-dl4j-starter`
- `utils-support-deeplearning-jitllm-starter`
- `utils-support-deeplearning-mxnet-starter`
- `utils-support-deeplearning-onnx-starter`
- `utils-support-deeplearning-opencv-starter`
- `utils-support-deeplearning-paddle-starter`
- `utils-support-deeplearning-pytorch-starter`
- `utils-support-deeplearning-safetensors-starter`
- `utils-support-deeplearning-sherpa-starter`
- `utils-support-deeplearning-tensorflow-starter`
- `utils-support-deeplearning-wevisone-starter`

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`org.openpnp:opencv`、`ai.djl.onnxruntime:onnxruntime-engine`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
