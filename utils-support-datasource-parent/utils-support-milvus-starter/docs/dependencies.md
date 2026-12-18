# utils-support-milvus-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-milvus"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `io.grpc:grpc-netty-shaded` | compile |  |
| `io.grpc:grpc-protobuf` | compile |  |
| `io.grpc:grpc-stub` | compile |  |
| `io.grpc:grpc-api` | compile |  |
| `io.grpc:grpc-core` | compile |  |
| `io.grpc:grpc-context` | compile |  |
| `io.grpc:grpc-util` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：无
- 外部基础 starter：无
- 第三方：`io.grpc:grpc-netty-shaded`、`io.grpc:grpc-protobuf`、`io.grpc:grpc-stub`、`io.grpc:grpc-api`、`io.grpc:grpc-core`、`io.grpc:grpc-context`、`io.grpc:grpc-util`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
