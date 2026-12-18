# utils-support-webtransport-starter

WebTransport 服务端的 **`Server` SPI 实现**（别名 `webtransport`）。提供会话/消息模型、引擎进程监管与本地 NDJSON 桥；QUIC/HTTP/3/WebTransport 帧层由侧车引擎提供。

> 为什么是侧车：Jetty 12.1 的 HTTP/3 模块只有 control/push/qpack 三类单向流与 `Headers/Data/Settings/GoAway` 帧，**没有 WebTransport 流类型（0x41）与 RFC 9297 数据报**；Maven Central 也没有任何 Java WebTransport 制品（2026-12-18 实测）。因此 Java 侧只做「会话编排 + 进程监管 + 本地桥」，帧层交给独立引擎进程。

## 1. 能力

| 能力 | 状态 | 说明 |
|---|---|---|
| `Server` SPI（`@Spi("webtransport")`） | 支持 | `WebTransportServer`，索引 `META-INF/extensions/com.chua.common.support.network.server.Server` |
| 生命周期（start/stop/close） | 支持 | 复用 `AbstractServer`；`doStart` 起桥 → 拉起引擎 → 等 `READY` |
| 会话表与广播 | 支持 | `getSessions()` / `send(sid, payload)` / `broadcast(payload)` |
| 事件回调 | 支持 | `WebTransportListener`（`onOpen` / `onMessage` / `onClose`） |
| 本地桥 | 支持 | 回环 TCP + 行协议（UTF-8，Base64 载荷） |
| 引擎进程监管 | 支持 | 环境变量透传、`READY <port>` 就绪握手、超时/提前退出 fail-fast、`destroy→destroyForcibly` 收尾 |
| 配置校验 | 支持 | 缺 `plugin.webtransport.sidecar` 或 TLS 材料直接抛 `IllegalStateException`（不降级明文、不假装可用） |
| HTTP/3 + WebTransport 帧层 | **未提供** | 由侧车引擎实现（见 §6） |
| 运行时链路 | **未实测** | 未在本机启动引擎/服务 |

## 2. 配置

| 属性 | 默认 | 说明 |
|---|---|---|
| `-Dplugin.webtransport.cert` | 无 | PEM 证书链路径（必填） |
| `-Dplugin.webtransport.key` | 无 | PEM 私钥路径（必填） |
| `-Dplugin.webtransport.sidecar` | 无 | 引擎命令，如 `python C:\wt\sidecar.py` 或 `wt-engine.exe`（必填） |
| `-Dplugin.webtransport.bridge-port` | `0` | 本地回环桥端口，0 = 自动分配 |
| `-Dplugin.webtransport.origins` | 空 | 允许的 Origin，逗号分隔；空 = 不限制（开发用） |
| `-Dplugin.webtransport.start-timeout` | `15000` | 等待 `READY` 的毫秒数 |
| `-Dplugin.webtransport.max-sessions` | `1024` | 会话准入上限，超限向引擎回 `REJECT` |

监听地址/UDP 端口取 `ServerSetting.host` / `ServerSetting.port`。

## 3. 引擎契约（侧车实现方）

环境变量：

| 变量 | 含义 |
|---|---|
| `WT_LISTEN_HOST` / `WT_LISTEN_PORT` | UDP 监听地址与端口 |
| `WT_CERT` / `WT_KEY` | PEM 证书链与私钥 |
| `WT_BRIDGE_PORT` | 引擎应主动连接的 `127.0.0.1` 桥端口 |
| `WT_ORIGINS` | 允许的 Origin（逗号分隔，空表示不限制） |

就绪：在 stdout 打印一行 `READY <实际UDP端口>`。

桥行协议（一行一条，字段单个空格分隔，二进制 Base64，空字段写 `-`）：

```text
引擎 → Java：OPEN  <sid> <peer> <origin>
              MSG   <sid> <payload>
              CLOSE <sid> <code> <reason>
Java → 引擎：SEND   <sid> <payload>
              CLOSE  <sid> <code> <reason>
              REJECT <sid>
```

## 4. 用法

```java
ServerSetting setting = new ServerSetting();
setting.setHost("0.0.0.0");
setting.setPort(4433);

WebTransportServer server = (WebTransportServer) ServiceProvider.of(Server.class).getExtension("webtransport");
// 若用 builder：Server.builder().setting(setting).server("webtransport").build()
server.addListener(new WebTransportListener() {
    @Override
    public void onMessage(WebTransportSession session, byte[] payload) {
        session.send(payload);              // 回显
    }
});
server.start();
int udpPort = server.getPort();
```

## 5. 依赖

| 坐标 | 提供什么 |
|---|---|
| `com.chua:utils-support-common-starter` | `Server` / `AbstractServer` / `ServerSetting` / `ProtocolType` 契约 |

无第三方运行时依赖；引擎是外部进程。

## 6. 未完成项（必须写清）

1. **侧车引擎未随仓库交付**。可选实现：
   - Rust `wtransport`（自包含单二进制，本机已装 cargo）；
   - Python `aioquic`（纯 Python，本机已装 Python 3.10，但 aioquic 的 WebTransport 服务端 API 需按其文档落地）；
   - Node `@fails-components/webtransport`（**不推荐**：npm 包无预编译二进制，需 node-gyp 现场编译 quiche）。
2. **未做真实链路验收**：需要起引擎 + Java 宿主（UDP + TLS + 浏览器 `new WebTransport()`），当前未获准在本机启动进程。
3. **`ProtocolType` 未新增枚举**：`getProtocolType()` 归 `HTTP`（WebTransport 承载在 HTTP/3），`getProtocol()` 覆写为 `webtransport`；原因是 `utils-support-common-starter` 当前正被其他会话改动（`AioHttpServer` 缺 `attachBodyPump`/`pumpBodyThenRead`，模块编译失败），无法 install 新枚举。

## 7. 构建与测试

```bash
# 只编译
mvn -o -pl utils-support-middleware-parent/utils-support-jetty-parent/utils-support-webtransport-starter compile -DskipTests

# 门户测试（SPI 发现 / fail-fast / 桥行协议 / 引擎进程监管）
mvn -o -pl utils-support-middleware-parent/utils-support-jetty-parent/utils-support-webtransport-starter test \
  -Dmaven.test.skip=false -DskipTests=false
```

实测（2026-12-18）：编译 `BUILD SUCCESS`；测试 `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`（`WebTransportServerPortalTest`，引擎侧用 `FakeWebTransportEngine` 替身，真实 QUIC 未测）。
