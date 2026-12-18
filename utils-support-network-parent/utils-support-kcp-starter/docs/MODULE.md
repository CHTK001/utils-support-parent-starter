模块：utils-support-kcp-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-kcp-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：KCP 可靠 UDP 传输集成：基于 com.github.l42111996:kcp-base (Java KCP over Netty) 实现 KcpServer 消息服务器与 KcpClient 请求-响应客户端，并提供 **scatter 的 KCP 节点服务端与帧传输 SPI 实现**（`kcp`）。
- 依赖方向：上游 `utils-support-common-starter`（scatter 契约 + Server 契约）+ kcp-base/netty；下游为需要 KCP 传输的宿主（scatter 协议设为 `kcp` 即生效）。
- 边界：归属本模块——KCP 消息服务端/客户端/同步通道/HTTP 简化客户端，以及 scatter 的 `ScatterNodeServerProvider(kcp)`、`ScatterFrameTransport(kcp)`、`KcpScatterBuilder`；不归属——scatter 的发现编排与成员表合并（归 common）、DNS（归 dns-starter）。
- 装配入口：SPI 索引 `META-INF/extensions` 现提供 5 个接口、5 条实现登记（含 scatter 两项）。
- 协作契约：提供 SPI：`network.server.Server`、`network.server.SyncServer`、`network.sync.SyncClient`、`scatter.node.ScatterNodeServerProvider`、`scatter.transport.ScatterFrameTransport`；消费 SPI：`scatter` 契约来自 common。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.Server（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.SyncServer（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.SyncServer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.sync.SyncClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.sync.SyncClient 索引（实现明细见 §3） |
| scatter 节点服务端（协议 `kcp`） | 支持 | `KcpScatterNodeServer` + `KcpNodeServerProvider`；`KcpScatterTransportTest#twoNodesConvergeOverKcp` 两节点真实组网 |
| scatter 帧传输（协议 `kcp`） | 支持 | `KcpScatterFrameTransport`（长度前缀帧 + KCP 短会话）；`KcpScatterTransportTest#frameRoundTripOverKcp` |
| KCP 类型化构建器（配置在 common，实现在本模块） | 支持 | `com.chua.common.support.scatter.builder.KcpScatterBuilder.kcp()`：协议固定 kcp、`option()` 只接受 `kcp.*`；参数校验在 common `ScatterBuilderTypedTest` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.Server | kcp | com.chua.kcp.support.server.KcpServer | utils-support-kcp-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.SyncServer | kcp | com.chua.kcp.support.sync.KcpSyncServer | utils-support-kcp-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.SyncServer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.sync.SyncClient | kcp | com.chua.kcp.support.sync.KcpSyncClient | utils-support-kcp-starter | 支持 | META-INF/extensions/com.chua.common.support.network.sync.SyncClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.scatter.node.ScatterNodeServerProvider | kcp | com.chua.kcp.support.scatter.KcpNodeServerProvider | utils-support-kcp-starter | 支持 | 索引 `.../scatter.node.ScatterNodeServerProvider`；`ScatterBuilder#buildNodeServer` 在 `protocol=kcp` 时命中 |
| com.chua.common.support.scatter.transport.ScatterFrameTransport | kcp | com.chua.kcp.support.scatter.KcpScatterFrameTransport | utils-support-kcp-starter | 支持 | 索引 `.../scatter.transport.ScatterFrameTransport`；`ScatterSyncHelper#exchange` 按节点协议命中 |

## 4. 任务：已完成

- ~~scatter KCP 传输落地：`KcpScatterNodeServer`（长度前缀帧、跨包缓冲）、`KcpNodeServerProvider`、`KcpScatterFrameTransport`（连接建立后在 `onConnected` 首帧发请求）；**类型化构建器 `KcpScatterBuilder` 按「配置入口在 common」口径放在 `com.chua.common.support.scatter.builder`**（本模块不再持有）~~（2026-12-18，证据：`KcpScatterTransportTest` 3/3：真实 KCP 帧往返（含连续三次短会话复用，验证服务端跨包缓冲按会话清理）+ `protocol=kcp` 命中 provider + 两节点 seed 组网双向收敛；编码 BOM=0 / U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：KcpServer、KcpSyncClient、KcpSyncServer、`KcpClient`（`connect/disconnect/isConnected/close` 全都有，故实现 common 的 `com.chua.common.support.network.client.Client` 契约）；scatter：`KcpScatterNodeServer`、`KcpScatterFrameTransport`、`KcpNodeServerProvider`（构建器 `KcpScatterBuilder` 在 common 的 `scatter.builder`）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；scatter 传输/节点服务端按 `kcp` 别名注册，`protocol=kcp` + 引入本模块即启用；KCP 参数固定（MTU 1400、nodelay(1,2,true)），客户端与服务端必须同口径
- 易踩坑：① **请求帧必须带 4 字节长度头**（服务端按长度前缀切帧，直接写裸帧会被当成长度字段丢弃）；② KCP 客户端**必须在 `onConnected` 回调里写首帧**（与既有 KcpClient 的 `register:` 同口径），`connect()` 返回后立刻写可能发生在握手前；③ 既有 `KcpServer`/`KcpClient` 的 `execute(topic,...)` 服务端没有回包实现（只支持订阅/注解分发），不要拿它当 scatter 的请求-响应通道；④ 服务端收到 0 长度帧视为握手帧忽略
- 最近一次大任务结论：2026-12-18 新增 scatter KCP 传输与类型化构建器，两节点 seed 组网实测收敛；全套 3/3 通过（`KcpScatterTransportTest`）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
