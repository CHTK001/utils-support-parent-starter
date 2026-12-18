# utils-support-datalake-sink-s7-starter

模块：utils-support-datalake-sink-s7-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-s7-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：自带 ISO-on-TCP（RFC1006）与 S7comm 报文编解码的 S7 客户端，并向数据湖提供主动采集器（别名 `s7`）。
- 依赖方向：上游 `utils-support-common-starter`（SPI/工具）；下游数据湖宿主（运行时需显式引入 `utils-support-datalake-sink-starter`，本模块以 `provided` 引用契约）。
- 边界：本模块归 S7 协议编解码与轮询采集；不归点位业务规则（映射、清洗、落库在管线/Sink），不实现写 PLC，不提供被动采集器（S7 无标准服务端语义）。
- 装配入口：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`（`s7=`）；无 Spring 自动配置。
- 协作契约：`ActiveCollector` / `ConfigurableCollector` / `DataHandler`；`S7Client` 可独立作为协议客户端使用。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| COTP 连接协商（CR → CC，机架/槽位推导远端 TSAP） | 支持 | `S7Client.connect`；`S7ActiveCollectorPortalTest` 真实 TCP 往返 |
| Setup Communication（PDU 480 / 并行任务 1） | 支持 | `S7Client.setupCommunication`；同上 |
| Read Var：DB / M / I / Q 区，单次 1~200 字节 | 支持 | `S7Client.readArea`；测试覆盖 DB 区 word/dint |
| 解码 byte/word/int/dint/real（大端） | 支持 | `S7ActiveCollector.decode`；测试断言 42 与 raw `002A` / `0000002A` |
| 主动采集（点位表轮询 + 短连接，投递管线） | 支持 | `S7ActiveCollector`；测试 2/2 |
| 写 PLC | 不支持 | 无真机条件下未实现（权限/序列号校验不可伪造） |
| 被动采集 | 不支持 | S7 设备本身即从站，协议没有「设备写我方」的标准服务端 |
| 真实 S7-300/1200/1500 兼容性 | 未实测 | 只用最小 S7 应答器做过协议往返，未连真机 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | s7 | `com.chua.s7.support.S7ActiveCollector` | utils-support-datalake-sink-s7-starter | 支持 | 索引 `META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`；`S7ActiveCollectorPortalTest` 2/2 |
| `com.chua.datalake.support.spi.collection.PassiveCollector` | - | -（不提供） | - | 不支持 | S7 无标准服务端可被动接收，见 §2 |

## 4. 任务：已完成

- ~~归入数据湖并更名：network → datalake-parent/`utils-support-datalake-sink-s7-starter`~~（2026-12-17，证据：`mvn -o compile` EXIT=0、datalake 父 POM validate EXIT=0）

- ~~S7 客户端（ISO-on-TCP / S7comm 读取）与主动采集器~~（2026-12-16，证据：新增 `S7Setting` / `S7Client` / `S7ActiveCollector` + 索引；`S7ActiveCollectorPortalTest` 2/2 真实 TCP（最小 S7 应答器：CC/Setup/Read Var；DB1 word=42、dint=42、raw 断言、管线投递、无点位 fail-fast）；模块 `mvn -o -f pom.xml test` BUILD SUCCESS）

## 5. 任务：进行中

- 真实 PLC 联调（S7-1200/1500 的 TSAP 与访问权限、M/I/Q 区实测）：需要可用设备与网络，当前无。

## 6. 任务：未完成

- 写 PLC（DB/输出）：需要真机权限与安全策略确认，未实现。
- BACnet / OPC UA / DNP3 采集器：按协议另立 starter（同批计划，未开始）。

## 7. 上下文说明（大任务后必更新）

- 关键类：`S7Setting`（host/port/rack/slot/timeout、`remoteTsap()`）、`S7Client`（CR/CC、Setup、Read Var、解码静态方法在采集器）、`S7ActiveCollector`（点位表、短连接轮询、失败按点/按轮计数）。
- 当前有效口径：每轮新建连接并关闭（不维护长连接）；单点失败只计失败继续其它点；缺省 `type=word`；`area` 只认 DB/M/I/Q。
- 易踩坑：S7 地址字段是**位地址**（字节×8），请求里要换算；读响应的 `lengthBits` 对 BYTE/WORD 是比特数，字节数需 `/8`；PDU 引用必须回读校验，错位会读到上一条响应。
- 最近一次结论：协议往返与采集投递在本机自建应答器上通过；真机兼容性未实测，README 已如实标注。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
