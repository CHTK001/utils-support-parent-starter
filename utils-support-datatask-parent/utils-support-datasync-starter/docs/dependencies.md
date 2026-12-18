# utils-support-datasync-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-datasync"]
  UP0["utils-support-datasync-agent"] --> CUR
  CUR --> DOWN0["utils-support-datalake"]
  CUR --> DOWN1["utils-support-network"]
  CUR --> DOWN2["utils-support-rsocket"]
  CUR --> DOWN3["utils-support-socketio"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-datasync-agent-starter` | compile |  |
| `org.yaml:snakeyaml` | compile |  |

## 下游（同仓反向依赖本模块）

- `utils-support-datalake-starter`
- `utils-support-network-starter`
- `utils-support-rsocket-starter`
- `utils-support-socketio-starter`

## 归类

- 同仓内部：`utils-support-datasync-agent-starter`
- 外部基础 starter：无
- 第三方：`org.yaml:snakeyaml`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
