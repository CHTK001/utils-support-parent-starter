模块：utils-support-kafka-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-kafka-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：Kafka 消息中间件集成（utils-support-kafka-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-kafka-starter）
- 依赖方向：上游 kafka-clients（原生客户端）+ utils-support-datasource-starter（中间件 SPI 契约）
- 边界：不持有业务表；不实现宿主管理端或规则
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、3 条实现登记（DispatcherProvider / MiddlewareClientProvider / StreamChangeSource）
- 协作契约：提供 SPI：com.chua.common.support.concurrent.dispatcher.DispatcherProvider、com.chua.datasource.support.middleware.MiddlewareClientProvider、com.chua.common.support.stream.change.StreamChangeSource；消费 SPI：无（ServiceProvider.of 命中 0 处）

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.concurrent.dispatcher.DispatcherProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |
| Kafka `StreamChangeSource`（持久化事件流适配） | 支持 | `KafkaStreamChangeSource` + `META-INF/extensions/com.chua.common.support.stream.change.StreamChangeSource`（别名 `kafka-stream`）；真实 KRaft broker 8/8 验证通过（PortalTest，2026-12-22） |
| Kafka 单分区位点续读（topic:partition:offset） | 支持 | `KafkaStreamChangePortalTest#realKafkaConsumesCommitsAndResumesFromPosition` 真实验证：seedPosition 从最后一个已处理 offset+1 续读 |
| 多分区精确按分区续读 | 不支持 | 单源只记录最近确认位点所在分区；需要精确续读时按分区建源（源码注释已说明） |
| 回调失败重投（at-least-once） | 支持 | `failedDeliveryDoesNotAdvancePosition`：失败不提交、后续成功记录才推进位点 |
| 消费组提交失败不推进位点 | 支持 | `commitFailureKeepsPositionBehind`：提交失败上抛 `onError`，`currentPosition()` 保持旧值 |
| 无消费组模式（仅内存位点，不提交 broker offset） | 支持 | `withoutConsumerGroupOffsetsAreNotCommitted`：不提交、位置仅内存，重启依赖 seedPosition |
| 真实 Kafka broker 验收 | 支持 | 2026-12-22 192.168.200.200 KRaft 单节点（bitnamilegacy/kafka:3.9.0），测试后容器与镜像已清理 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.concurrent.dispatcher.DispatcherProvider | kafka | com.chua.kafka.support.dispatcher.KafkaDispatcherProvider | utils-support-kafka-starter | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | kafka | com.chua.kafka.support.spi.KafkaClientProvider | utils-support-kafka-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.stream.change.StreamChangeSource | kafka-stream | com.chua.kafka.support.stream.KafkaStreamChangeSource | utils-support-kafka-starter | 支持 | META-INF/extensions/com.chua.common.support.stream.change.StreamChangeSource 索引登记；真实 broker PortalTest 8/8 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~Kafka StreamChangeSource 适配（kafka-stream SPI）~~（2026-12-22，证据：`KafkaStreamChangePortalTest` 8/8（真实 KRaft broker，0 skipped）；编译 EXIT=0；容器与镜像已清理）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 多分区精确位点续读（按分区建源可绕过，未实现单源多分区游标）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：KafkaClientProvider、KafkaDispatcherProvider、KafkaStreamChangeSource（`kafka-stream`）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）
- Kafka Streams 位点语义：`<topic>:<partition>:<offset>`，`currentPosition()` 是最后成功处理（消费组模式下还需提交成功）的位点；`seedPosition(r)` 从 `offset+1` 续读；无消费组用随机 group.id 且不提交 broker offset，恢复依赖 seedPosition；未指定位点时 `auto.offset.reset=earliest`（extraProps 可覆盖）。
- 易踩坑：KafkaConsumer 构造必须带 `group.id`（即使手动 seek 消费者也要，否则 `InvalidGroupIdException`）；回调抛异常不提交位点、下次重新拉到该消息（at-least-once）；多分区时单源位点只保证不早于最近确认位点所在分区。
- 真实 broker 验收口径：`mvn -o -pl utils-support-middleware-parent/utils-support-kafka-starter test -Dtest=KafkaStreamChangePortalTest -DskipTests=false -Dmaven.test.skip=false "-Dstream.probe.kafka.url=<host:port>"`，无该属性时真实用例自动跳过（7 run / 1 skipped）。
- 最近一次大任务结论：新增 kafka-stream 持久化事件流适配并真实 KRaft broker 8/8 验证（2026-12-22）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
