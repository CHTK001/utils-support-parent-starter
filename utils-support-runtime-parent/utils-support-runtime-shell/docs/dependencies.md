# utils-support-runtime-shell · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-runtime-shell"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-runtime-core"] --> CUR
  UP2["utils-support-runtime-apm"] --> CUR
  CUR --> DOWN0["utils-support-runtime"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | provided |  |
| `com.chua:utils-support-runtime-core` | provided |  |
| `com.chua:utils-support-runtime-apm` | provided |  |

## 下游（同仓反向依赖本模块）

- `utils-support-runtime-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-runtime-core`、`utils-support-runtime-apm`
- 外部基础 starter：无
- 第三方：无

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
