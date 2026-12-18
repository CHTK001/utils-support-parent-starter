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
| WebTransport（HTTP/3） | 不支持 | `jetty-http3-common-12.1.15` 的 `StreamType` 仅 control/push/qpack，无 WT 流类型 0x41；`frames` 包无 `Http3Datagram`；Maven Central `webtransport` 制品数 0（2026-12-18 实测） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.container.WebContainer | jetty / eclipse-jetty | com.chua.jetty.support.container.JettyWebContainer | utils-support-jetty-starter | 支持 | `META-INF/extensions/com.chua.common.support.network.container.WebContainer`（两行同实现） |
| com.chua.runtime.core.manager.RuntimeLauncher | JETTY | com.chua.jetty.support.launcher.JettyRuntimeLauncher | utils-support-jetty-starter | 支持 | `META-INF/extensions/com.chua.runtime.core.manager.RuntimeLauncher` |
| com.chua.common.support.network.server.Server | - | - | - | 不支持 | 未提供 WebTransport 服务端实现；原因见 §2 末行与 §6 |

## 4. 任务：已完成

- ~~Jetty 12 WebContainer（HTTP/1.1 + h2c + HTTPS/ALPN HTTP2 + WAR 部署 + 上下文卸载 + 访问日志 + 端口回写）~~（2026-12-18，证据：`mvn -pl ... compile` BUILD SUCCESS，`Compiling 2 source files`）
- ~~Jetty RuntimeLauncher（SPI `JETTY`，参数与 `TOMCAT` 同构）~~（2026-12-18，证据：同上编译；`@Spi("JETTY")` + 索引）
- ~~SPI 索引与父模块接入~~（2026-12-18，证据：两份 extensions 文件；`utils-support-middleware-parent/pom.xml` 的 `<module>`、`jetty.version`、8 条 DM）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- **WebTransport 服务端（`Server` SPI）**：阻塞在传输栈。Jetty 12.1.15 的 HTTP/3 只实现 control/push/qpack 三类单向流与 `Headers/Data/Settings/GoAway` 帧，缺 RFC 9297 数据报与 WebTransport 流（0x41 + sessionId）。可选项：①自研 HTTP/3 帧层（extended CONNECT + capsule + WT 流 + 数据报）；②侧车（Node `@fails-components/webtransport` / Go `webtransport-go`），Java 侧只做进程与网关管理；③等 Jetty 上游提供 WT 模块。**当前不提供半成品实现**。
- **运行时验收**：真实起 Jetty 容器、部署 WAR、HTTP/h2c 冒烟、`port=0` 回写与卸载行为均未实测（未获准在本机启动服务）。
- `charset` / `maxRequestBodySize` / PEM 证书映射未做（差异已在 README §4 声明）。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`com.chua.jetty.support.container.JettyWebContainer`（容器）、`com.chua.jetty.support.launcher.JettyRuntimeLauncher`（启动器）。
- 当前有效口径：Jetty 12.1.15 整族同版（server / ee10 / http2），`jetty.version` 在 `utils-support-middleware-parent` 单源托管；与 Jetty 11（guacamole）不可同 classpath。
- 易踩坑：① `WebAppContext` 需要 `jetty-ee10-webapp`，`setContextPath` 不接受结尾斜杠（本类已 `normalizeContextPath`）；② 部署必须发生在 `start()` 前，否则 `contexts` 未构建（本类自动延迟到 `doStart`）；③ 缺 KeyStore 时**不能**降级为明文，当前直接抛错；④ 首次编译需要联网拉 ee10/http2 制品（本地仓原先只有 server/util/io/http 12.1.15）。
- 最近一次大任务结论：2026-12-18 落地 Jetty WebContainer 与 RuntimeLauncher，编译 `EXIT=0`；WebTransport 以「无可用 HTTP/3 WT 栈」为由未实现，留待选型决策。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
