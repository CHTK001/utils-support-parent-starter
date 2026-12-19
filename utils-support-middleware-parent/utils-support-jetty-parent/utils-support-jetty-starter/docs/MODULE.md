模块：utils-support-jetty-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-jetty-parent/utils-support-jetty-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：`WebContainer` 与 `RuntimeLauncher` 的 Jetty 12.1（ee10）实现，按现有 Tomcat / Undertow 实现的同一契约内嵌部署 WAR。
- 依赖方向：上游（`utils-support-common-starter` 的容器契约、`utils-support-runtime-core` 的启动器契约、Jetty 12.1 六个制品）／下游（任何需要嵌入式 Jetty 的部署壳或运行时管理端）。
- 边界：本模块负责 Jetty 引擎构建、连接器与 TLS、WAR 部署与上下文卸载、端口回写；不负责业务 Servlet、不负责 Spring 装配、不实现 HTTP/3 之上的 WebTransport（见 §6）。
- 装配入口：`META-INF/extensions/com.chua.common.support.network.container.WebContainer`（`jetty` / `eclipse-jetty`）与 `META-INF/extensions/com.chua.runtime.core.manager.RuntimeLauncher`（`JETTY`）。
- 协作契约（与相邻模块）：`WebContainerSetting` / `DeployUnitType` / `ContainerException` 来自 common；`RuntimeArtifact` / `RuntimeStatus` / `CmdResult` 来自 runtime-core 与 common。调用方与 Tomcat/Undertow 实现完全同构。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| `WebContainer` 实现（`jetty`） | 支持 | `JettyWebContainer` + `@Spi({"jetty","eclipse-jetty"})` + extensions 索引 |
| `RuntimeLauncher` 实现（`JETTY`） | 支持 | `JettyRuntimeLauncher` + `@Spi("JETTY")` + extensions 索引 |
| 生命周期（init/start/stop/restart/undeploy） | 支持 | 继承 `AbstractWebContainer`，实现 `doStart/doStop/doDeploy/doUndeploy` |
| HTTP/1.1 | 支持 | `HttpConnectionFactory(httpConfig)` |
| h2c（明文 HTTP/2 升级） | 支持 | `HTTP2CServerConnectionFactory(httpConfig)`（无 TLS 分支） |
| HTTPS + ALPN HTTP/2 | 支持 | `SslContextFactory.Server` + `HTTP2ServerConnectionFactory`；缺 KeyStore 抛 `ContainerException`（fail-closed） |
| WAR / JAR / EAR 部署 | 支持 | `WebAppContext#setWar` + `setExtractWAR(setting.isUnpackWar())` + `setParentLoaderPriority(true)` |
| 运行中上下文卸载 | 支持 | `ContextHandlerCollection#undeployHandler(Handler, Callback)` |
| 启动阶段补部署 | 支持 | `deployPendingUnits()` 合并 `deployedUnits` 与 `setting.deployUnits(autoDeploy)`，按上下文路径去重 |
| 端口回写（`port=0`） | 支持 | `getPort()` 读 `ServerConnector#getLocalPort()` |
| 访问日志 | 支持 | `CustomRequestLog` + `RequestLogWriter`（NCSA 扩展格式，`yyyy_mm_dd.request.log`） |
| `classpath:` 归档路径 | 支持 | `resolveFile` 经 ClassLoader 资源解析 |
| `charset` / `maxRequestBodySize` 映射 | 不支持 | 未映射（与 Tomcat 实现存在已知差异，README §4 已声明） |
| PEM 证书（`ssl.certPath` / `ssl.keyPath`） | 不支持 | 只接受 KeyStore；PEM 需先转 PKCS12（fail-closed） |
| 运行中新增部署 | 不支持 | `AbstractWebContainer#deploy` 运行中直接拒绝（契约限制） |
| WebTransport 帧层（Server/Client） | 支持 | `com.chua.jetty.support.webtransport` + 随模块 `sidecar/`（Rust `wtransport` 0.7）；Jetty 12.1 本身无 WT 层（依据见 §3 末行与 README §6） |
| 真实 WT 链路（本机回环） | 支持（实测） | `WebTransportEngineLiveTest` 2/2：真实引擎 + 自签 TLS + `wt-client` 回环、`WebTransportClient ↔ WebTransportServer` 双向消息 |
| 浏览器 `new WebTransport()` | 未实测 | 需可信证书或浏览器忽略证书参数 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.container.WebContainer | jetty / eclipse-jetty | com.chua.jetty.support.container.JettyWebContainer | utils-support-jetty-starter | 支持 | `META-INF/extensions/com.chua.common.support.network.container.WebContainer`（两行同实现） |
| com.chua.runtime.core.manager.RuntimeLauncher | JETTY | com.chua.jetty.support.launcher.JettyRuntimeLauncher | utils-support-jetty-starter | 支持 | `META-INF/extensions/com.chua.runtime.core.manager.RuntimeLauncher` |
| com.chua.common.support.network.server.Server | webtransport | com.chua.jetty.support.webtransport.WebTransportServer | utils-support-jetty-starter | 支持 | `META-INF/extensions/com.chua.common.support.network.server.Server` |
| com.chua.common.support.network.client.Client | webtransport | com.chua.jetty.support.webtransport.WebTransportClient | utils-support-jetty-starter | 支持 | `META-INF/extensions/com.chua.common.support.network.client.Client` |
| Jetty HTTP/3（框架能力） | - | - | org.eclipse.jetty.http3 | 不支持 | `jetty-http3-common` 101 类 / `http3-server` 29 类 / `http3-client` 23 类均无 WebTransport、Datagram；`jetty-core/jetty-http3` 模块清单无 webtransport（2026-12-18 源码核对） |

## 4. 任务：已完成

- ~~Jetty 12 WebContainer（HTTP/1.1 + h2c + HTTPS/ALPN HTTP2 + WAR 部署 + 上下文卸载 + 访问日志 + 端口回写）~~（2026-12-18，证据：`mvn -pl ... compile` BUILD SUCCESS，`Compiling 2 source files`）
- ~~Jetty RuntimeLauncher（SPI `JETTY`，参数与 `TOMCAT` 同构）~~（2026-12-18，证据：同上编译；`@Spi("JETTY")` + 索引）
- ~~SPI 索引与父模块接入~~（2026-12-18，证据：两份 extensions 文件；`utils-support-middleware-parent/pom.xml` 的 `<module>`、`jetty.version`、8 条 DM）
- ~~WebTransport `Server`/`Client`（会话表 / 单发 / 广播 / 监听器 / 回环桥 / 引擎监管 / fail-fast）并入本模块~~（2026-12-18，证据：`mvn -o -pl ... compile` `EXIT=0`，独立模块已删除）
- ~~Rust 侧车（`sidecar/`，`wtransport` 0.7，server/client 双模式）与真实链路验收~~（2026-12-18，证据：`cargo build --release` 成功；`Tests run: 5, Failures: 0, Errors: 0, Skipped: 0` —— `WebTransportEngineLiveTest` 2/2 含真实引擎回环与 Client↔Server 双向消息）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- **浏览器 `new WebTransport()`**：需要可信证书（或浏览器忽略证书参数）与真实页面；目前只有仓库自带 `wt-client` 与 `WebTransportClient` 在回环上验证。
- **数据报（datagram）未接入**：引擎只转发双向流的行消息；桥协议无通道标识，接入前要扩成 `MSG <sid> <kind> <payload>`。
- **生产 TLS**：`plugin.webtransport.self-signed` / `insecure` 仅开发/验收；生产必须给 PEM 证书链与私钥（server）与系统根证书（client）。
- **`ProtocolType.WEB_TRANSPORT` 枚举**：本应新增到 `utils-support-common-starter` 的 `ProtocolType`，但该模块当时被其它会话改坏（`AioHttpServer` 缺 `attachBodyPump` / `pumpBodyThenRead`，`mvn install` 失败），无法发布新枚举；当前以 `HTTP` + `getProtocol()="webtransport"` 表达。
- **Jetty 容器运行时验收**：真实起容器、部署 WAR、HTTP/h2c 冒烟、`port=0` 回写与卸载行为均未实测（未获准在本机启动服务）。
- `charset` / `maxRequestBodySize` / PEM 证书映射未做（差异已在 README §4 声明）。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`com.chua.jetty.support.container.JettyWebContainer`（容器）、`com.chua.jetty.support.launcher.JettyRuntimeLauncher`（启动器）、`com.chua.jetty.support.webtransport.*`（`WebTransportServer` / `WebTransportClient` / `WebTransportBridge` / `WebTransportSidecar` / `WebTransportSession`）+ `sidecar/`（Rust）。
- 当前有效口径：Jetty 12.1.15 整族同版（server / ee10 / http2），`jetty.version` 在 `utils-support-middleware-parent` 单源托管；与 Jetty 11（guacamole）不可同 classpath。**Jetty 只有 HTTP/3，没有 WebTransport**（源码核对：`jetty-core/jetty-http3` 模块无 webtransport，三个 http3 jar 零 WT/Datagram 类），WT 帧层由模块内 Rust 侧车提供（server/client 双模式）。
- 易踩坑：① `WebAppContext` 需要 `jetty-ee10-webapp`，`setContextPath` 不接受结尾斜杠（本类已 `normalizeContextPath`）；② 部署必须发生在 `start()` 前，否则 `contexts` 未构建（本类自动延迟到 `doStart`）；③ 缺 KeyStore 时**不能**降级为明文，当前直接抛错；④ 首次编译需要联网拉 ee10/http2 制品（本地仓原先只有 server/util/io/http 12.1.15）；⑤ 桥字段用空格分隔，`reason` 必须 Base64；空字段写 `-`；⑥ `ProcessBuilder.environment().put(k, null)` 会 NPE，自签/客户端模式下 Sidecar 已把 `null` 归一为空串；⑦ Windows `cargo build` 的 `ring` 需要可写 `%TEMP%`，否则 `cc-rs` 报 `Cannot create temporary file ... Permission denied`（把 `TMP`/`TEMP` 指到可写目录，`CARGO_TARGET_DIR` 放仓外）。
- 最近一次大任务结论：2026-12-18 WebTransport 并入 `utils-support-jetty-starter`（独立模块删除），Server/Client 均落地，`Tests run: 5` 全绿（含真实引擎 + 自签 TLS 回环与 Client↔Server 双向消息）；浏览器与 datagram 待接入。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
