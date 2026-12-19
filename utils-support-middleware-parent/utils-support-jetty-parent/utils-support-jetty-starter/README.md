# utils-support-jetty-starter

`WebContainer` 与 `RuntimeLauncher` 的 **Jetty 12.1（ee10）** 实现。引入本模块后，`ServiceProvider.of(WebContainer.class).getExtension("jetty")`
与 `RuntimeLauncher.find("JETTY")` 即可用，调用方与 Tomcat / Undertow 实现完全同构（同一组契约、同一组参数）。

## 1. 能力

| 能力 | 状态 | 说明 |
|---|---|---|
| `WebContainer`（SPI 名 `jetty` / `eclipse-jetty`） | 支持 | Jetty 12.1 `Server` + `ServerConnector`，生命周期由 `AbstractWebContainer` 统一管理 |
| `RuntimeLauncher`（SPI 名 `JETTY`） | 支持 | 与 `TomcatRuntimeLauncher` 同参数（WAR 路径 / 上下文 / 端口 / 容器名） |
| HTTP/1.1 | 支持 | `HttpConnectionFactory` |
| h2c（明文 HTTP/2） | 支持 | `HTTP2CServerConnectionFactory`（未启用 TLS 时） |
| HTTPS + ALPN HTTP/2 | 支持 | `SslContextFactory.Server` + `HTTP2ServerConnectionFactory`；**只接受 KeyStore（JKS/PKCS12）**，缺 KeyStore 直接失败，不静默降级明文 |
| WAR / 可执行 JAR / EAR 部署 | 支持 | 一律按 Web 应用上下文（`WebAppContext`）部署，与 Tomcat 实现口径一致 |
| 上下文热卸载 | 支持 | `ContextHandlerCollection.undeployHandler` |
| 访问日志 | 支持 | `CustomRequestLog` + `RequestLogWriter`（NCSA 扩展格式，按天滚动） |
| 端口回写 | 支持 | `port=0` 时 `getPort()` 返回真实监听端口 |
| WebTransport（HTTP/3） | **不支持** | 见 §6：Jetty 12.1 的 HTTP/3 模块没有 `Http3Datagram`，也没有 WebTransport 流类型（0x41），无法在其上组装 WT 会话 |

## 2. 用法

```java
// 1) 作为 WebContainer 直接部署 WAR
WebContainer container = ServiceProvider.of(WebContainer.class).getExtension("jetty");

WebContainerSetting setting = new WebContainerSetting();
setting.setHost("0.0.0.0");
setting.setPort(8080);
setting.setMaxThreads(200);
setting.setMinSpareThreads(10);
setting.setGracefulShutdownTimeout(30);

WebContainerSetting.DeployUnit unit = new WebContainerSetting.DeployUnit();
unit.setPath("D:/deploy/app.war");
unit.setContextPath("/app");
unit.setType(DeployUnitType.WAR);
unit.setAutoDeploy(true);
setting.addDeployUnit(unit);

container.initialize(setting);
container.start();          // deployAll 由启动阶段自动补做
int port = container.getPort();
container.undeploy("/app"); // 运行中卸载上下文（只停该应用）
container.stop();
```

```java
// 2) 通过运行时启动器（与 TOMCAT 同参数，第 4 个 args 换成容器名即可切换实现）
RuntimeArtifact artifact = new RuntimeArtifact();
artifact.setName("demo");
artifact.setExecutable(Path.of("D:/deploy/app.war"));
artifact.setArgs(List.of("/app", "8080", "jetty"));

RuntimeLauncher launcher = RuntimeLauncher.find("JETTY");
launcher.start(artifact);
launcher.status();   // RUNNING
launcher.stop(artifact);
```

## 3. 部署语义

- **部署只允许发生在启动前**：`AbstractWebContainer#deploy` 在运行中会直接拒绝；`deployAll()` 与显式 `deploy()` 都会在 `start()` 时统一落地（避免 Jetty 在未启动的 `Server` 上启动 handler）。
- 启动阶段会合并两类单元：显式 `deploy()` 记录的单元 + `setting.getDeployUnits()` 里 `autoDeploy=true` 的单元；按上下文路径去重。
- 卸载走 `ContextHandlerCollection.undeployHandler`，只停对应 `WebAppContext`，不影响同进程其它上下文。
- `classpath:` 前缀的归档路径按类加载器资源解析，与 Tomcat 实现一致。

## 4. 配置项

`WebContainerSetting` 在本实现里生效的字段：

| 字段 | 作用 |
|---|---|
| `host` / `port` | 连接器监听地址与端口（`port=0` 自动分配） |
| `maxThreads` / `minSpareThreads` | `QueuedThreadPool` 上下限 |
| `connectionTimeout` | 同时作为连接空闲超时与线程池空闲超时（毫秒） |
| `gracefulShutdownTimeout` | `Server#setStopTimeout`（秒） |
| `unpackWar` | `WebAppContext#setExtractWAR` |
| `accessLogEnabled` / `accessLogDirectory` | 访问日志开关与目录 |
| `ssl.enabled` / `ssl.keyStorePath` / `ssl.keyStorePassword` / `ssl.keyStoreType` / `ssl.keyPassword` | TLS（**必须给 KeyStore**） |

**未生效（与 Tomcat 实现对齐的已知差异）**：`charset`、`maxRequestBodySize`、`ssl.certPath` / `ssl.keyPath`（PEM 形式）在 Jetty 实现里没有映射；需要时用 Jetty 原生 API 或宿主的 Jetty 配置。PEM 证书请先转成 PKCS12 KeyStore。

## 5. 依赖

| 坐标 | 提供什么 |
|---|---|
| `com.chua:utils-support-common-starter` | `WebContainer` / `AbstractWebContainer` / `WebContainerSetting` 契约与通用工具 |
| `com.chua:utils-support-runtime-core` | `RuntimeLauncher` 契约与 `RuntimeArtifact` / `RuntimeStatus` |
| `org.eclipse.jetty:jetty-server` | Jetty 引擎主体（`Server` / `ServerConnector` / `HttpConfiguration` / `RequestLog`） |
| `org.eclipse.jetty.ee10:jetty-ee10-servlet` | jakarta.servlet 6 的 Servlet 上下文 |
| `org.eclipse.jetty.ee10:jetty-ee10-webapp` | `WebAppContext`（WAR 部署与卸载） |
| `org.eclipse.jetty.http2:jetty-http2-server` | h2c / ALPN HTTP/2 连接工厂 |

版本由父 POM `utils-support-middleware-parent` 的 `jetty.version`（`12.1.15`）单源托管。

## 6. 已知限制与未完成项

1. **Jetty 本身没有 WebTransport（只有 HTTP/3）**，因此 WT 的帧层由**本模块内置的 Rust 侧车**（`sidecar/`，`wtransport` 0.7）提供，Java 侧只做会话编排与进程监管。Jetty 侧实测依据（2026-12-18）：
   - `jetty-core/jetty-http3` 的模块清单只有 `client / client-transport / common / qpack / server / tests`，**没有 webtransport 模块**；
   - `jetty-http3-common`（101 类）/ `http3-server`（29 类）/ `http3-client`（23 类）类名与常量里**零 WebTransport、零 Datagram**；`StreamType` 只有 control(0x0) / push(0x1) / qpack(0x2,0x3)，`frames` 只有 `Headers/Data/Settings/GoAway/Frame`；
   - Maven Central 搜 `webtransport` 命中 0 个制品；`HttpHeader.C_PROTOCOL` 只说明能表达 extended CONNECT，没有会话/流/数据报实现。
2. **Jetty 12.1 与 Jetty 11 不可同 classpath**：仓库里 guacamole 仍用 Jetty 11（javax.servlet）；同一进程不要同时引入两代。
3. **运行中不支持新增部署**（契约限制），只支持运行中卸载。
4. `charset` / `maxRequestBodySize` / PEM 证书未映射（见 §4）。

## 7. 构建与验证

```bash
# 首次需要联网拉取 Jetty 12.1.15 的 ee10/http2 制品（本地仓原只有 server/util/io/http）
mvn -pl utils-support-middleware-parent/utils-support-jetty-parent/utils-support-jetty-starter compile -DskipTests
```

实测（2026-12-18）：`BUILD SUCCESS`，`Compiling 2 source files`，`Exit=0`。
**运行时行为（真实起容器、部署 WAR、浏览器/HTTP 冒烟）尚未实测**——本机未获准启动服务。

## 8. WebTransport（`Server` / `Client`）

本模块同时提供 `Server`（别名 `webtransport`）与 `Client`（别名 `webtransport`）两个 SPI 实现，包 `com.chua.jetty.support.webtransport`；QUIC/HTTP3/WT 帧层由模块内 `sidecar/`（Rust `wtransport` 0.7，server/client 双模式）提供。

| 配置（`plugin.webtransport.*`） | 默认 | 说明 |
|---|---|---|
| `sidecar` | 无 | 引擎命令（必填），如 `...\wt-sidecar.exe` |
| `cert` / `key` | 无 | server 的 PEM 证书链与私钥（`self-signed=true` 时可省略） |
| `self-signed` | `false` | server 生成自签证书（仅开发/验收） |
| `url` | 无 | client 目标 `https://host:port`（必填） |
| `insecure` | `false` | client 关闭证书校验（仅开发/验收） |
| `bridge-port` | `0` | 本地回环桥端口（0 = 自动） |
| `start-timeout` | `15000` | 等 `READY` 的毫秒数 |
| `max-sessions` | `1024` | server 会话上限 |

客户端协议：每个会话一条双向流，消息按行（`\n`）分隔的 UTF-8 文本；`WebTransportClient` 固定使用服务端分配的 `s1` 会话。

```java
// 服务端
WebTransportServer server = new WebTransportServer(setting);
server.addListener(new WebTransportListener() {
    @Override public void onMessage(WebTransportSession s, byte[] payload) { s.send(payload); }
});
server.start();

// 客户端（同一 SPI 名，两个方向独立）
WebTransportClient client = new WebTransportClient();
client.addListener(new WebTransportListener() {
    @Override public void onMessage(WebTransportSession s, byte[] payload) { System.out.println(new String(payload)); }
});
client.connect();
client.sendText("hello");
client.close();
```

引擎构建（产物不随仓库提交）与验收：

```bash
cd .../utils-support-jetty-starter/sidecar
cargo build --release            # Windows: 先把 TMP/TEMP 指到可写目录

# 真实链路测试（未设置环境变量则跳过，不冒充通过）
WT_SIDECAR_BIN=<...>\wt-sidecar.exe WT_CLIENT_BIN=<...>\wt-client.exe \
mvn -o -pl .../utils-support-jetty-starter test -Dmaven.test.skip=false -DskipTests=false
```

实测（2026-12-18）：`Tests run: 5, Failures: 0, Errors: 0, Skipped: 0` —— 门户 3/3 + 真实链路 2/2（`wt-client` 回环 `ping`/`pong`；`WebTransportClient ↔ WebTransportServer` 双向消息）。**浏览器 `new WebTransport()` 与 datagram 未实测**。
