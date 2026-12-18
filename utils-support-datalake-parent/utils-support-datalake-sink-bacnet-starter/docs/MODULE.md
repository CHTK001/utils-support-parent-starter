# utils-support-datalake-sink-bacnet-starter

模块：utils-support-datalake-sink-bacnet-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-bacnet-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：自带 BACnet/IP（BVLC + NPDU + APDU）报文编解码的客户端，并向数据湖提供主动采集器（别名 `bacnet`）。
- 依赖方向：上游 `utils-support-common-starter`；数据湖契约（`ActiveCollector` 等）以 `provided` 引用，宿主运行时显式引入 `utils-support-datalake-sink-starter`。
- 边界：本模块归 BACnet 协议编解码与轮询采集；不归点位业务规则、不实现写设备属性（WriteProperty / 写优先）、不实现 COV 与「本机作为 BACnet 设备」的被动能力。
- 装配入口：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`（`bacnet=`）；无 Spring 自动配置。
- 协作契约：`ActiveCollector` / `ConfigurableCollector` / `DataHandler`；`BacnetClient` 可独立使用（发现 + 读属性）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Who-Is 广播 → 收集 I-Am（设备实例号） | 支持 | `BacnetClient.whoIs`；`BacnetActiveCollectorPortalTest#whoIsShouldDiscoverDevice` 真实 UDP |
| ReadProperty 单播（Confirmed-REQ → ComplexACK） | 支持 | `BacnetClient.readProperty`；测试读取 analogInput 1 presentValue |
| 应用标签解码（bool/unsigned/signed/real/double/octet/char/enum/objectId） | 支持 | `BacnetClient.decodeApplication`；测试断言 real=42.5 |
| 主动采集（点位表轮询 + 短连接 + 投递管线） | 支持 | `BacnetActiveCollector`；测试 3/3 |
| WriteProperty / 写优先 | 不支持 | 写设备属性需要设备级权限与安全策略，未实现 |
| COV 订阅、本机作为 BACnet 设备（被动采集） | 不支持 | 被动侧需要实现 BACnet 对象/服务端，当前未做 |
| 跨网段路由（DNET/SNET）、分段/分块传输 | 不支持 | 只做同一 BACnet/IP 网络内的单播与本地广播 |
| 真实 BACnet 设备兼容性 | 未实测 | 只用自建最小设备应答器验证协议往返，未连真机 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | bacnet | `com.chua.bacnet.support.BacnetActiveCollector` | utils-support-datalake-sink-bacnet-starter | 支持 | 索引 `META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`；测试 3/3 |
| `com.chua.datalake.support.spi.collection.PassiveCollector` | - | -（不提供） | - | 不支持 | 需要本机实现 BACnet 设备与 COV/写服务，见 §6 |

## 4. 任务：已完成

- ~~归入数据湖并更名：network → datalake-parent/`utils-support-datalake-sink-bacnet-starter`~~（2026-12-17，证据：`mvn -o compile` EXIT=0、datalake 父 POM validate EXIT=0）

- ~~BACnet/IP 客户端（Who-Is / ReadProperty）与主动采集器~~（2026-12-16，证据：新增 `BacnetSetting` / `BacnetClient` / `BacnetActiveCollector` + 索引；`BacnetActiveCollectorPortalTest` 3/3 真实 UDP（analogInput 1 presentValue=42.5f 并投递 `pipe-bacnet`、`whoIs` 命中设备实例 1、无点位 fail-fast）；`mvn -o -f pom.xml test` BUILD SUCCESS；模块已在 `utils-support-network-parent` 与根 POM `dependencyManagement` 登记）

## 5. 任务：进行中

- 真实 BACnet 设备联调（网关/控制器、COV、写优先）：需要设备与网络，当前无。

## 6. 任务：未完成

- 被动采集（本机作为 BACnet 设备：对象表、ReadProperty 服务、WriteProperty/COV 接收）：需要对象模型与服务端实现，未开始。
- 写设备属性（WriteProperty / 写优先）：需设备权限与安全策略确认。
- OPC UA / DNP3 采集器：按协议另立 starter（同批计划）。

## 7. 上下文说明（大任务后必更新）

- 关键类：`BacnetSetting`（host/port/localPort/timeout）、`BacnetClient`（whoIs、readProperty、APDU 定位与标签解码）、`BacnetActiveCollector`（点位表、短连接轮询、按点/按轮失败计数）。
- 当前有效口径：只做同一 BACnet/IP 网段的单播与本地广播；每轮新建 UDP socket；缺省 `property=presentValue`、`objectType=analogInput`；`localPort=0` 由系统分配。
- 易踩坑：**上下文标签的 class 位是 0x08、长度只占低 3 位**（0x19 = tag 1 / len 1），按应用标签的 `0x0F` 取长度会把属性标签当成 9 字节；ComplexACK 里 service choice 不是标签，解析要从 APDU 第 4 字节（`apdu+3`）开始找 opening tag `0x3E`；BVLC 的 length 字段包含 4 字节 BVLC 头。
- 最近一次结论：协议往返与采集投递在本机自建设备上通过；真机、COV、写与被动侧均未实测，已在 README/§2 标注。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
