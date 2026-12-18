模块：utils-support-support-starter｜仓库：utils-support-parent-starter｜路径：utils-support-core-parent/utils-support-support-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：认证对象分片分发底座。服务端按清单与分片下发源码，客户端验签、重组后经 `ScriptMarker` 创建完整对象，并支持定时拉取与版本热替换；纯 Java，不依赖 Spring。
- 依赖方向：上游依赖 `utils-support-common-starter`（契约、TCP、keylog、ScriptMarker 门户）；下游为 `spring-support-support-starter` 装配层及直接使用底座的宿主。测试期才引入 `utils-support-asm-starter` 的 `dynamic` 标记器。
- 边界：归本模块的是分发协议、服务端帧处理、客户端拉取/重组、Holder 原子替换与监听契约；不归本模块的是 Spring 配置绑定、宿主业务存储(OAuth/OIDC 认证协议实现)、以及 `ScriptMarker` 的具体语言引擎实现。源码执行风险由调用方保证发布源可信。
- 装配入口：Java 门户为 `SupportTcpServerFactory.createAndStart(...)` 与 `SupportObjectClient`；Spring 入口在下游 `spring-support-support-starter` 的 `SupportAutoConfiguration`。
- 协作契约（与相邻模块）：消费 common 的 `TcpServer/TcpClient`、`ServerSetting`、`KeyLogCodec/SupportKeyPairs`、`ScriptMarker`（经 `ServiceProvider` 按名取）；向 Spring 层提供 `SupportPayloadStore`、`SupportAuthenticator`、`SupportUpdateListener` 三个可替换契约。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 清单优先短路：同版本不拉分片、不重编译 | 支持 | `SupportObjectClient.pollOne` 先拉 `OP_MANIFEST`，`STATUS_NOT_CHANGED` 直接返回；`SupportObjectPortalTest.secondPullWithoutNewVersionKeepsInstance` 与双进程探针 A3 |
| 清单验签、年龄与源码上限门禁 | 支持 | `SupportObjectClient` 验 HMAC、检查 `expired` 与 `maxSourceBytes`；门户测试 `tamperedManifestSignatureIsRejected`；报告 `认证对象分发生产级验收.md` |
| 分片逐片拉取、哈希校验与整源重组 | 支持 | `pullAndAssemble` 逐片校验归属/哈希/长度后按偏移拼装，再校验整源 SHA-256；门户测试首次拉取与尾随帧拒绝 |
| 经 `ScriptMarker.createObject(String, Object...)` 建对象并原子换入 Holder | 支持 | `SupportObjectClient.pollOne` 第 4–5 步；`SupportObjectHolder.replaceFrom`；门户测试断言真实方法返回值 `hello-v1/hello-v2` |
| 定时轮询拉取新版（单飞、固定间隔） | 支持 | `SupportObjectClient.start` 用单线程 `scheduleWithFixedDelay`；门户测试 `batchedPollKeepsWorkingAfterStart` 与双进程探针 A7 |
| 更新/失败/未变更监听回调，失败保留旧对象 | 支持 | `SupportUpdateListener` 三路回调；`pollOnce` 捕获异常后 `notifyFailed`，Holder 不变；门户测试未认证与验签失败用例 |
| appkey 身份认证（HMAC + 时间窗 + nonce 去重） | 支持 | `SupportAuth` + `AppKeySupportAuthenticator`；门户测试契约断言同 nonce 第二次拒绝 |
| keylog 传输加密（长期 X25519 + 每帧临时密钥） | 支持 | 复用 common `KeyLogCodec/StreamCodec` 与 `SupportKeyPairs`；门户测试与双进程探针均走真实 keylog 握手 |
| 内存载荷发布与按版本分片读取 | 支持 | `InMemorySupportPayloadStore.publish/current/fragment`，发布临界区保证版本顺序；门户测试与双进程探针 |
| 版本历史、回滚、删除审计、持久化存储 | 支持 | `SupportPayloadStore` 已补 `versions/manifest/source/rollback/remove/objectIds`；内存与 `FileSupportPayloadStore` 均保留整代，文件版重启可恢复；门户测试 `versionHistoryRollbackAndStatusAreVisibleThroughPortal`、`fileStoreSurvivesRestartAndKeepsHistory` |
| 拉取指数退避与抖动、连续失败指标 | 支持 | `SupportObjectClient` 自调度退避（base×2^failures 封顶 + jitter）并维护 `SupportObjectStatus` 连续失败/最后成功失败/下次重试；门户测试与双进程探针 A2/A5/A9 |
| 宿主注入 Marker（解析器契约） | 支持 | `SupportMarkerResolver` 契约 + SPI 默认实现；客户端优先已注入解析器，Spring 侧可注入宿主解析 Bean |
| OAuth/OIDC 等身份协议实现 | 不支持 | 当前只有 appkey 实现；后续应以 `SupportAuthenticator` 新实现替换，协议字段不变 |
| 跨机真实网络与大源码压测 | 未实测 | 本轮为同机双进程回环；跨机时延、丢包重连与大分片吞吐未测 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.support.support.spi.SupportPayloadStore` | （契约，无 SPI 名） | `InMemorySupportPayloadStore` | utils-support-support-starter | 支持 | `spi/SupportPayloadStore.java`、`server/InMemorySupportPayloadStore.java`；门户测试与双进程探针真实发布/读取 |
| `com.chua.support.support.spi.SupportAuthenticator` | （契约，无 SPI 名） | `AppKeySupportAuthenticator` | utils-support-support-starter | 支持 | `spi/SupportAuthenticator.java`、`spi/AppKeySupportAuthenticator.java`；门户测试验签、时间窗与 nonce 去重 |
| `com.chua.support.support.spi.SupportUpdateListener` | （契约，无 SPI 名） | 宿主实现（接口本身） | 宿主/Spring 监听 Bean | 支持 | `spi/SupportUpdateListener.java`；门户测试与 Spring 上下文测试均记录 UPDATED/SAME/FAILED |
| `com.chua.common.support.lang.script.marker.ScriptMarker`（消费） | `dynamic` 等按登记名 | `DynamicScriptMarker` 等宿主实现 | utils-support-asm-starter 等 | 支持 | `SupportObjectClient` 经 `ServiceProvider` 按 `registration.markerName()` 取；门户测试断言 dynamic 真实建对象 |
| `com.chua.common.support.network.tcp.TcpClient/TcpServer`（消费） | `jdk-tcp` 等 | `JdkTcpClient/JdkTcpServer` | utils-support-common-starter | 支持 | `client/SupportObjectClient` 注入 `TcpClient`，`server/SupportTcpServerFactory` 创建 `JdkTcpServer`；双进程探针真实往返 |

说明：本模块自定义的三个契约接口没有 `@Spi`/`META-INF/extensions` 索引，靠构造注入与宿主 Bean 提供实现；源码 grep `META-INF/extensions` 在本模块为 0 处自有索引，`@Spi` 仅出现在所消费的 common 契约上。

## 4. 任务：已完成

- ~~认证对象分片分发底座与 Spring 装配层落地~~（2026-12-13，证据：门户测试 9/9、Spring 上下文测试 3/3、双进程探针 14/14，报告 `认证对象分发生产级验收.md`）
- ~~协议门禁加固：清单自洽、空源码拒绝、帧严格消费、时间窗溢出安全、旧类加载器释放~~（2026-12-13，证据：门户测试新增不一致清单/空源码/尾随帧回归）
- ~~模块 README 与父级索引登记~~（2026-12-13，证据：模块 README、根/core 索引条目）
- ~~生产级双进程复验与截图更新~~（2026-12-14，证据：双进程探针 14/14、`10-双进程复验证据页.png`、报告 `07-平台能力/认证对象分发/认证对象分发/认证对象分发.md`）
- ~~增强功能落地：版本历史/回滚契约、文件持久化、退避与状态快照、Marker 注入解析~~（2026-12-14，证据：门户测试 11/11、双进程探针 16/16、`11-双进程增强验收证据页.png`）

## 5. 任务：进行中

- 异构 Marker 与大源码跨进程回归（开始日期：2026-12-14；阻塞：需确认第二种 Marker 引擎可离线装配；下一步：选定引擎后补同链路断言）

## 6. 任务：未完成

- 数据库版持久化实现（原因：当前只有内存与文件两种存储；前置：选定宿主数据库方言与台账表结构）
- OAuth/OIDC 身份协议实现（原因：当前只有 appkey；前置：以 `SupportAuthenticator` 新实现接入，协议字段不变）
- 非 dynamic Marker 同链路回归与大源码/跨机压测（原因：当前只实测 dynamic 与同机回环）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：协议在 `protocol`（`SupportManifest/SupportFragment/SupportAuth/SupportFrame`）；服务端在 `server`（`SupportTcpServerFactory/SupportTcpServerHandler/InMemorySupportPayloadStore`）；客户端在 `client`（`SupportObjectClient/SupportObjectHolder`）；密钥工具 `SupportKeyPairs`。
- 当前有效口径：客户端本地登记 `objectId + markerName + constructorArgs`，服务端只按 `objectId` 发源码；清单先行短路，验签/年龄/上限/哈希全过才建对象；替换成功才关旧快照，失败保留旧对象。传输加密必须走 keylog，清单签名密钥与 appkey 密钥分离。
- 易踩坑：不要调用 SPI 单例 `marker.close()` 释放单个对象（会清全局标记器状态，只应关闭快照独占的 `AutoCloseable` 类加载器）；不要把 SPI 的 `dynamic` 实现带进生产依赖（仅测试期引入）；不要在未验签时打开明文降级。
- 最近一次大任务结论：双进程生产级验收 14/14 PASS，门户测试 9/9；剩余风险集中在持久化、回滚、退避与状态面，页面只能在真实管理接口之后建设。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
