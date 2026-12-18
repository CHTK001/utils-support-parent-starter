# utils-support-webtransport-starter

WebTransport 服务端的 **`Server` SPI 实现**（别名 `webtransport`）。提供会话/消息模型、引擎进程监管与本机回环 NDJSON 桥；QUIC/HTTP3/WebTransport 帧层由随模块交付的 **Rust 侧车**（`sidecar/`，基于 `wtransport`）提供。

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
| 配置校验 | 支持 | 缺 `plugin.webtransport.sidecar` 或 TLS 材料直接抛 `IllegalStateException`（不降级明文、不假装可用）；`self-signed=true` 时允许省略证书 |
| HTTP/3 + WebTransport 帧层 | 支持 | 随仓库的 Rust 侧车 `sidecar/`（`wtransport` 0.7，quinn/rustls），会话双向流按行转发 |
| 真实 QUIC 链路 | 已实测（本机回环） | `WebTransportEngineLiveTest`：真实引擎 + 自签 TLS + 真实 WT 客户端 `ping`/`pong` 往返通过 |
| 浏览器 `new WebTransport()` | 未实测 | 需要可信证书或浏览器忽略证书参数；见 §6 |

## 2. 配置

| 属性 | 默认 | 说明 |
|---|---|---|
| `-Dplugin.webtransport.cert` | 无 | PEM 证书链路径（`self-signed=true` 时可省略） |
| `-Dplugin.webtransport.key` | 无 | PEM 私钥路径（`self-signed=true` 时可省略） |
| `-Dplugin.webtransport.sidecar` | 无 | 引擎命令（必填），如 `...\wt-sidecar.exe`；本机回环验收用 `sidecar` 目录构建产物 |
| `-Dplugin.webtransport.self-signed` | `false` | 让引擎生成自签证书（**仅开发/验收**，生产必须给 cert/key） |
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
| `WT_SELF_SIGNED` | `1` 时忽略 CERT/KEY 生成自签证书（仅开发/验收） |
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

客户端侧（浏览器或仓库自带 `wt-client`）约定：**每个会话一条双向流**，消息按行（`\n`）分隔的 UTF-8 文本；服务端 `SEND` 以同样的行格式写回。数据报（datagram）暂未接入——桥载荷不带通道标识，混用无法区分流与数据报。

### 3.1 随仓库交付的 Rust 侧车

`sidecar/` 源码（`Cargo.toml` + `Cargo.lock` + `src/main.rs` + `src/bin/wt-client.rs`）：

- `wt-sidecar.exe` — 引擎：`wtransport` 0.7 + `quinn` + `rustls`，实现上表环境变量与桥行协议；
- `wt-client.exe` — 验收客户端：连 `https://host:port`、开双向流、发 `ping` 并打印回包（关闭证书校验，仅本地自签使用）。

二进制不随仓库提交（`cargo build --release` 产物），部署时放到目标机。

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

1. **浏览器侧未实测**：`new WebTransport()` 需要可信证书（或浏览器忽略证书参数）与真实页面；当前只有 Rust 客户端在回环上完成了 `ping`/`pong` 往返。
2. **数据报（datagram）未接入**：引擎只转发双向流的行消息；桥行协议没有通道标识，接入前要先扩协议（如 `MSG <sid> <kind> <payload>`）。
3. **生产 TLS**：`self-signed=true` 仅开发/验收；生产必须给 PEM 证书链与私钥。
4. **`ProtocolType` 未新增枚举**：`getProtocolType()` 归 `HTTP`（WebTransport 承载在 HTTP/3），`getProtocol()` 覆写为 `webtransport`；原因是 `utils-support-common-starter` 当次被其他会话改动（`AioHttpServer` 缺 `attachBodyPump`/`pumpBodyThenRead`，模块编译失败），无法 install 新枚举。
5. **Windows 构建注意**：`cargo build` 的 `ring` 依赖 C 编译器，默认 `%TEMP%` 可能被策略拒绝（表现为 `cc-rs` 报 `Cannot create temporary file ... Permission denied`）——构建时把 `TMP`/`TEMP` 指到可写目录（如 `D:\ch\project\temp\wt-build-tmp`），并用 `CARGO_TARGET_DIR` 把产物放到仓外，避免 `target/` 进仓库。

## 7. 构建与测试

```bash
# Java 侧
mvn -o -pl utils-support-middleware-parent/utils-support-jetty-parent/utils-support-webtransport-starter compile -DskipTests

# 引擎（仓外产物，Windows 需先设 TMP/TEMP）
cd .../utils-support-webtransport-starter/sidecar
cargo build --release

# 门户测试（SPI / fail-fast / 桥协议 / 进程监管；不需要引擎二进制）
mvn -o -pl .../utils-support-webtransport-starter test -Dmaven.test.skip=false -DskipTests=false

# 真实引擎测试（设置两个环境变量后同上命令；未设置则跳过）
#   WT_SIDECAR_BIN=<...>\wt-sidecar.exe
#   WT_CLIENT_BIN=<...>\wt-client.exe
```

实测（2026-12-18）：编译 `BUILD SUCCESS`；测试 `Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`——`WebTransportServerPortalTest` 3/3（替身引擎）+ `WebTransportEngineLiveTest` 1/1（真实 `wtransport` 引擎 + 自签 TLS + 真实 WT 客户端，`ping`→`pong` 往返，3.7s）。
