# utils-support-kcp-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-kcp"]
  UP0["utils-support-common"] --> CUR
  CUR --> DOWN0["utils-support-datalake-sink"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.github.l42111996:kcp-base` | compile |  |
| `com.github.l42111996:kcp-fec` | compile |  |
| `io.netty:netty-buffer` | compile |  |
| `io.netty:netty-transport` | compile |  |
| `io.netty:netty-transport-classes-epoll` | compile |  |
| `io.netty:netty-codec` | compile |  |
| `org.jctools:jctools-core` | compile |  |
| `io.netty:netty-transport-classes-kqueue` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-datalake-sink-starter`

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`com.github.l42111996:kcp-base`、`com.github.l42111996:kcp-fec`、`io.netty:netty-buffer`、`io.netty:netty-transport`、`io.netty:netty-transport-classes-epoll`、`io.netty:netty-codec`、`org.jctools:jctools-core`、`io.netty:netty-transport-classes-kqueue`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
