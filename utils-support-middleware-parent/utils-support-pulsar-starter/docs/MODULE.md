模块：utils-support-pulsar-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-pulsar-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：Pulsar 持久化事件流适配（SPI 别名 `pulsar-stream`），实现 common 层 `StreamChangeSource` 契约
- 依赖方向：上游 `org.apache.pulsar:pulsar-client`（版本由 middleware 父 POM 单源管理）+ `utils-support-common-starter`（SPI 与事件流契约）
- 边界：只做 topic 事件流消费适配；不持有业务表、不提供 HTTP API、不实现 Pulsar Functions/事务/消费组确认
- 装配入口：`META-INF/extensions/com.chua.common.support.stream.change.StreamChangeSource` → `pulsar-stream`
- 协作契约：提供 SPI `com.chua.common.support.stream.change.StreamChangeSource`；消费 SPI：无

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| `pulsar-stream` SPI 构造与位点格式校验 | 支持 | `PulsarStreamChangePortalTest` 本地 5/5（含 `ServiceProvider.of(...).getNewExtension("pulsar-stream", ...)`） |
| `MessageId` Base64 位点（`currentPosition` / `seedPosition`） | 支持 | `PulsarStreamChangeSource#encode/decode`，`startMessageId + startMessageIdInclusive` 从 seed 的下一条续读 |
| 回调失败不推进位点（至少一次） | 支持 | `PulsarStreamChangePortalTest#failedDeliveryDoesNotAdvancePosition` |
| 成功消费推进位点 | 支持 | `PulsarStreamChangePortalTest#successfulDeliveryAdvancesPosition` |
| 真实 Pulsar broker 消费与位点续读 | 支持 | `PulsarStreamChangePortalTest#realPulsarConsumesAndResumesFromSeed`，Pulsar 4.0.6 standalone 真实链路 6/6 通过（2026-12-23），容器与镜像验后已清理 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.stream.change.StreamChangeSource | pulsar-stream | com.chua.pulsar.support.stream.PulsarStreamChangeSource | utils-support-pulsar-starter | 支持 | META-INF/extensions/com.chua.common.support.stream.change.StreamChangeSource 索引登记；`@Spi("pulsar-stream")`；门户测试已覆盖 |

## 4. 任务：已完成

- ~~新增 utils-support-pulsar-starter 与 pulsar-stream SPI 适配~~（2026-12-22，证据：编译 EXIT=0；`PulsarStreamChangePortalTest` 真实 Pulsar 4.0.6 standalone 6/6、0 skipped）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`PulsarStreamChangeSource`（`pulsar-stream`），通过 `ServiceProvider.of(StreamChangeSource.class).getNewExtension("pulsar-stream", serviceUrl, topic[, clientProps, receiveTimeoutSeconds])` 创建。
- 位点语义：`MessageId.toByteArray()` 的 Base64 字符串；`currentPosition()` 是最后成功投递的消息 ID；`seedPosition(r)` 从 `r` 之后续读（Pulsar Reader 的 `startMessageId` 默认是排他起点，**不要加 `startMessageIdInclusive()`**，真实 broker 实测会重投 seed 本身）。无 seed 从 `MessageId.earliest` 起读。Reader 不提交消费组位点，调用方需持久化 `currentPosition()`。
- 边界：Pulsar 历史受 topic retention/TTL 约束，过期消息不可恢复；单 topic 顺序消费，未实现 multi-topic 合并游标。
- 易踩坑：Pulsar 4.x 的客户端构建器是 `ClientBuilder`（不是 `PulsarClient.Builder`）；`Reader.readNext(int, TimeUnit)` 抛受检 `PulsarClientException`，超时用 `PulsarClientException.TimeoutException` 识别并转 null；`Message` 接口含 `hasIndex()`/`getIndex()`（返回 `Optional<Long>`）。
