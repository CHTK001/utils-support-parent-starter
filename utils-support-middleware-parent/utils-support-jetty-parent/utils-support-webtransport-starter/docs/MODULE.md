模块：utils-support-webtransport-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-jetty-parent/utils-support-webtransport-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：`Server` SPI 的 WebTransport 实现（别名 `webtransport`），提供会话/消息模型、引擎进程监管与回环 NDJSON 桥。
- 依赖方向：上游（`utils-support-common-starter` 的 `Server` / `AbstractServer` / `ServerSetting` / `ProtocolType`）／下游（需要实时会话推送的宿主）。
- 边界：归本模块的是会话编排、事件分发、引擎生命周期与桥协议；不归属 QUIC/HTTP/3/WT 帧层（由侧车引擎提供），不归属业务鉴权与消息语义（宿主监听器决定）。
- 装配入口：`META-INF/extensions/com.chua.common.support.network.server.Server`（`webtransport=...WebTransportServer`）。
- 协作契约（与相邻模块）：与 `spring-support-socket-starter` 的 `SocketSessionTemplate` 无编译依赖；宿主可把 `WebTransportListener` 事件转成 `SocketSessionTemplate.send(...)`，与 sse/ndjson/socketio 走同一业务代码。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| `Server` SPI 实现 | 支持 | `WebTransportServer` + `@Spi("webtransport")` + extensions 索引 |
| 生命周期（start/stop/close） | 支持 | `WebTransportServer#doStart/#doStop`；`AbstractServer` 统一状态机 |
| 会话表 / 单发 / 广播 | 支持 | `getSessions()` / `send(sid,payload)` / `broadcast(payload)` |
| 事件回调（open/message/close） | 支持 | `WebTransportListener` + `WebTransportBridge#invokeSafely` 异常隔离 |
| 回环桥（TCP + 行协议） | 支持 | `WebTransportBridge`（只绑回环、Base64 载荷、`-` 占位空字段） |
| 引擎监管（环境变量 / READY / 超时 / 强杀） | 支持 | `WebTransportSidecar` |
| 会话上限准入（REJECT） | 支持 | `WebTransportSettings#maxSessions` + `WebTransportBridge#handleOpen` |
| 配置 fail-fast（缺引擎/缺证书） | 支持 | `WebTransportSettings#validate`，`doStart` 首行调用 |
| HTTP/3 / WebTransport 帧层 | 支持 | 随仓库 Rust 侧车 `sidecar/`（`wtransport` 0.7）：QUIC + HTTP/3 + WT 会话双向流 |
| 真实 QUIC 链路 | 支持（本机回环实测） | `WebTransportEngineLiveTest`：真实引擎 + 自签 TLS + 真实 WT 客户端 `ping`/`pong` |
| 浏览器 `new WebTransport()` | 未实测 | 需要可信证书或浏览器忽略证书参数；见 §6 |
| 独立 `ProtocolType.WEB_TRANSPORT` 枚举 | 不支持 | 归 `ProtocolType.HTTP` + `getProtocol()="webtransport"`；原因见 §6 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.Server | webtransport | com.chua.jetty.support.webtransport.WebTransportServer | utils-support-webtransport-starter | 支持 | `META-INF/extensions/com.chua.common.support.network.server.Server` |
| com.chua.common.support.network.container.WebContainer | - | - | - | 不支持 | WebTransport 不是 Servlet 容器能力；容器实现见兄弟模块 `utils-support-jetty-starter` |
| com.chua.runtime.core.manager.RuntimeLauncher | - | - | - | 不支持 | 未提供 WebTransport 的运行时启动器；引擎以进程监管器表达（`WebTransportSidecar`） |

## 4. 任务：已完成

- ~~WebTransport `Server` SPI（会话表 / 单发 / 广播 / 监听器 / 桥 / 引擎监管 / 配置 fail-fast）~~（2026-12-18，证据：`mvn -o -pl ... compile` `EXIT=0`，5 个源文件）
- ~~桥行协议与引擎环境变量契约（`WT_*` + `READY <port>`）~~（2026-12-18，证据：`WebTransportBridge` / `WebTransportSidecar` javadoc 与 README §3）
- ~~SPI 索引与父模块接入~~（2026-12-18，证据：extensions 文件；`utils-support-jetty-parent/pom.xml` 增加子模块）
- ~~门户测试：SPI 发现 / 配置 fail-fast / 桥行协议 / 引擎进程监管~~（2026-12-18，证据：`mvn -o -pl ... test -Dmaven.test.skip=false -DskipTests=false` → `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`，`WebTransportServerPortalTest` + `FakeWebTransportEngine`）
- ~~Rust 侧车引擎与真实链路验收（`wtransport` 0.7 + 自签 TLS + 真实 WT 客户端往返）~~（2026-12-18，证据：`sidecar/` 源码 + `cargo build --release` 成功；`WebTransportEngineLiveTest` 1/1，`Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- **浏览器侧验收**：`new WebTransport()` 需要可信证书（或浏览器忽略证书参数）与真实页面；目前只有仓库自带 `wt-client` 在回环上完成 `ping`/`pong` 往返。
- **数据报（datagram）未接入**：引擎只转发双向流的行消息；桥行协议没有通道标识，接入前要扩协议（如 `MSG <sid> <kind> <payload>`）。
- **生产 TLS**：`plugin.webtransport.self-signed=true` 仅开发/验收；生产必须配置 PEM 证书链与私钥（`WT_CERT`/`WT_KEY` 已透传）。
- **`ProtocolType.WEB_TRANSPORT` 枚举**：本应新增到 `utils-support-common-starter` 的 `ProtocolType`，但该模块当时被其它会话改坏（`AioHttpServer` 缺 `attachBodyPump` / `pumpBodyThenRead`，`mvn install` 失败），无法发布新枚举；当前以 `HTTP` + `getProtocol()="webtransport"` 表达。待 common 恢复后补枚举并改回。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`WebTransportServer`（SPI 入口）、`WebTransportBridge`（线协议）、`WebTransportSidecar`（进程监管）、`WebTransportSession`（会话句柄）、`WebTransportSettings`（配置）。
- 当前有效口径：Java 侧不碰 QUIC；一切帧层与 TLS 在引擎进程里；桥只绑回环，不做公网鉴权。
- 易踩坑：① 桥是**单引擎连接**模型，引擎重连会清空会话表（旧句柄自动标记关闭）；② 桥字段用空格分隔，`reason` 里的空格会占满第 4 段（解析用 `split(" ",4)`），因此 reason 必须 Base64，不能裸写；③ 空字段必须写 `-`，否则连续空格会被 `split` 吞掉；④ `READY` 未打印会按超时强杀并抛错，不要只靠进程存活判断就绪；⑤ `ProcessBuilder.environment().put(k, null)` 会 NPE——自签模式没有 cert/key，Sidecar 已把 `null` 归一为空串；⑥ Windows 上 `cargo build` 的 `ring` 需要 C 编译器，默认 `%TEMP%` 被策略拒绝时报 `cc-rs: Cannot create temporary file ... Permission denied`，构建时把 `TMP`/`TEMP` 指到可写目录，并用 `CARGO_TARGET_DIR` 把产物放仓外。
- 最近一次大任务结论：2026-12-18 落地 WebTransport 的 `Server` SPI、桥/监管层与 Rust 侧车，真实 WT 客户端回环往返通过（`Tests run: 4`）；浏览器与 datagram 仍待接入。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
