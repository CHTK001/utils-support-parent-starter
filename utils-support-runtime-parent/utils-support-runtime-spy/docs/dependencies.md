# utils-support-runtime-spy · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-runtime-spy"]
  UP0["utils-support-runtime-plugin"] --> CUR
  UP1["utils-support-common"] --> CUR
  UP2["utils-support-trace"] --> CUR
  CUR --> DOWN0["utils-support-runtime-agent"]
  CUR --> DOWN1["utils-support-runtime-apm"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-runtime-plugin` | compile |  |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-trace-starter` | compile |  |
| `org.ow2.asm:asm` | compile |  |
| `org.ow2.asm:asm-commons` | compile |  |

## 下游（同仓反向依赖本模块）

- `utils-support-runtime-agent`
- `utils-support-runtime-apm`

## 归类

- 同仓内部：`utils-support-runtime-plugin`、`utils-support-common-starter`、`utils-support-trace-starter`
- 外部基础 starter：无
- 第三方：`org.ow2.asm:asm`、`org.ow2.asm:asm-commons`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
