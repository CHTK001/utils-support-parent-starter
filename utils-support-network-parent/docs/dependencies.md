# utils-support-network-parent · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-network-parent"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `dnsjava:dnsjava` | compile |  |
| `org.apache.sshd:sshd-sftp` | compile |  |
| `net.i2p.crypto:eddsa` | compile |  |
| `io.netty:netty-all` | compile |  |
| `io.netty:netty-transport` | compile |  |
| `io.netty:netty-codec` | compile |  |
| `io.netty:netty-handler` | compile |  |
| `io.netty:netty-buffer` | compile |  |
| `io.netty:netty-common` | compile |  |
| `io.netty:netty-resolver` | compile |  |
| `io.netty:netty-transport-native-epoll` | compile |  |
| `io.netty:netty-transport-native-io_uring` | compile |  |
| `com.ngrok:ngrok-java` | compile |  |
| `com.ngrok:ngrok-java-native` | compile |  |
| `io.github.kcp-jvm:kcp-jvm` | compile |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：无
- 外部基础 starter：无
- 第三方：`dnsjava:dnsjava`、`org.apache.sshd:sshd-sftp`、`net.i2p.crypto:eddsa`、`io.netty:netty-all`、`io.netty:netty-transport`、`io.netty:netty-codec`、`io.netty:netty-handler`、`io.netty:netty-buffer`、`io.netty:netty-common`、`io.netty:netty-resolver`、`io.netty:netty-transport-native-epoll`、`io.netty:netty-transport-native-io_uring`、`com.ngrok:ngrok-java`、`com.ngrok:ngrok-java-native`、`io.github.kcp-jvm:kcp-jvm`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
