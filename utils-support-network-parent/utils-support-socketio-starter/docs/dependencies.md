# utils-support-socketio-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-socketio"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-datasync-agent"] --> CUR
  UP2["utils-support-datasync"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.corundumstudio.socketio:netty-socketio` | compile |  |
| `io.socket:socket.io-client` | compile |  |
| `com.chua:utils-support-datasync-agent-starter` | provided |  |
| `com.chua:utils-support-datasync-starter` | provided |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-datasync-agent-starter`、`utils-support-datasync-starter`
- 外部基础 starter：无
- 第三方：`com.corundumstudio.socketio:netty-socketio`、`io.socket:socket.io-client`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
