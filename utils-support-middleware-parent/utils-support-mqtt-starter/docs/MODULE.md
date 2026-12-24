模块：utils-support-mqtt-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-mqtt-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：MQTT 消息中间件集成，基于 Eclipse Paho，含 DispatcherProvider 及 Subscriber SPI 实现（utils-support-mqtt-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-mqtt-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、4 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.concurrent.dispatcher.DispatcherProvider、com.chua.common.support.network.annotations.ListenerParser、com.chua.common.support.network.server.Server、com.chua.datalake.support.spi.collection.PassiveCollector；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.concurrent.dispatcher.DispatcherProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.annotations.ListenerParser（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.annotations.ListenerParser 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.Server（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.PassiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.concurrent.dispatcher.DispatcherProvider | mqtt | com.chua.mqtt.support.dispatcher.MqttDispatcherProvider | utils-support-mqtt-starter | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.annotations.ListenerParser | mqtt | com.chua.mqtt.support.parser.MqttListenerParser | utils-support-mqtt-starter | 支持 | META-INF/extensions/com.chua.common.support.network.annotations.ListenerParser 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.Server | mqtt | com.chua.mqtt.support.server.MqttServer | utils-support-mqtt-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.PassiveCollector | mqtt-v5 | com.chua.mqtt.support.collector.MqttV5PassiveCollector | utils-support-mqtt-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引登记；本模块源码含实现类 |
| com.chua.common.support.task.idempotent.IdempotentProvider | mqtt | com.chua.mqtt.support.idempotent.MqttIdempotentProvider | utils-support-mqtt-starter | 支持 | 索引登记 + 本模块源码；`MqttIdempotentProviderTest` 1 个真链路用例（200.200 Docker eclipse-mosquitto:2 16383，系统属性 `kit.mqtt.broker` 门控，2026-12-15 曾 2/2，2026-12-24 删除纯 SPI 注册断言后剩 1/1；无属性时 skipped）；无参构造懒连接（SPI 取用不失败）；进程内串行不冒充跨进程 CAS |

## 4. 任务：已完成

- ~~弱断言清理：删除 `MqttIdempotentProviderTest.spiResolvesMqtt`~~（2026-12-24，证据：该方法仅断言 SPI `getExtension("mqtt")` 非 null；删除后保留 broker 门控的 `retainedClaimSemantics`，无属性环境 `Tests run: 1, Skipped: 1`，BUILD SUCCESS）
- ~~MqttIdempotentProvider（retained 幂等抢占）真链路验证~~（2026-12-15，证据：`MqttIdempotentProviderTest` 曾 2/2 真跑过（200.200 Docker eclipse-mosquitto:2 16383，Tests run: 2 全过 BUILD SUCCESS，日志 `temp/idem-round5-probe/mqtt-run2.log`）；2026-12-24 清理后剩 1 个真链路用例；镜像经 daocloud 代理拉取成功（此前直拉失败）；探针容器已删；顺带补模块 pom 的 junit-jupiter(test) 声明）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：PassiveCollector 契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中



## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：MqttDispatcherProvider、MqttListenerParser、MqttServer、MqttV5PassiveCollector
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-24 弱断言测试清理：`MqttIdempotentProviderTest` 删除 `spiResolvesMqtt`（仅 SPI assertNotNull），保留 `kit.mqtt.broker` 门控的 `retainedClaimSemantics`（无属性 `1 run / 1 skipped`）；2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
