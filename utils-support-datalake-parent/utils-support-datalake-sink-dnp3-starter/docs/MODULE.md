# utils-support-datalake-sink-dnp3-starter

模块：utils-support-datalake-sink-dnp3-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-dnp3-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：基于 stepfunc dnp3（Rust 原生绑定）的 DNP3 over TCP 主站（链路 + 关联 + 读 Class 0），并向数据湖提供主动采集器（别名 `dnp3`）。
- 依赖方向：上游 `utils-support-common-starter`（SPI/工具）与 `io.stepfunc:dnp3`；下游数据湖宿主运行时显式引入 `utils-support-datalake-sink-starter`（本模块以 `provided` 引用采集契约）。
- 边界：本模块归 DNP3 链路/应用层读与轮询采集；不归管线映射/清洗/落库（在管线与 Sink），不做控制命令、时间同步、文件传输、串口/TLS，也不提供被动采集器（从站语义与「设备写我方」不符）。
- 装配入口：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`（`dnp3=`）；无 Spring 自动配置。
- 协作契约：`ActiveCollector` / `ConfigurableCollector` / `DataHandler`；`Dnp3Master` 可独立作为协议主站使用。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| DNP3 over TCP 连接、链路层确认、重连策略 | 支持 | `Dnp3Master.connect`（`MasterChannel.createTcpChannel` + `ConnectStrategy`）；测试真实往返 |
| 关联（association）建立与 Class 0 启动扫描 | 支持 | `AssociationConfig`（`startupIntegrityClasses=class0`）；`Dnp3ActiveCollectorPortalTest` |
| 读 Class 0：二进制输入 / 模拟量输入 / 计数器（含时标） | 支持 | `Dnp3Master.readClass0` 的 `ReadHandler` 实现；测试断言 `binary[0]=true`、`analog[2]=220.5` |
| 主动采集（按间隔读 Class 0 + 点位筛选 + 投递管线） | 支持 | `Dnp3ActiveCollector`；测试 3/3 |
| 不配点位时输出全部 Class 0 点 | 支持 | `Dnp3ActiveCollector.select`；测试用例 2 |
| Windows x64 原生库加载 | 支持 | 本机 `x86_64-pc-windows-msvc/dnp3_ffi_java.dll` 实测（测试真实跑通） |
| 控制命令（Select/Operate）、时间同步、文件传输 | 不支持 | 未实现；本模块只读 |
| 串口 RTU / TLS 链路 | 不支持 | 未实现；只做 TCP |
| 主动上报（unsolicited）消费 | 不支持 | 关联配置关闭，接收侧不处理 |
| 被动采集 | 不支持 | 从站语义是「主站来读我」，不是「设备写我方」 |
| 真实 DNP3 设备/电网终端兼容性 | 未实测 | 只用进程内真实 outstation 做过协议往返，未连真机 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | dnp3 | `com.chua.dnp3.support.Dnp3ActiveCollector` | utils-support-datalake-sink-dnp3-starter | 支持 | 索引 `META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`；`Dnp3ActiveCollectorPortalTest` 3/3 |
| `com.chua.datalake.support.spi.collection.PassiveCollector` | - | -（不提供） | - | 不支持 | 从站语义与被动入站口径不符，见 §2 |

## 4. 任务：已完成

- ~~归入数据湖并更名：network → datalake-parent/`utils-support-datalake-sink-dnp3-starter`~~（2026-12-17，证据：`mvn -o compile` EXIT=0、datalake 父 POM validate EXIT=0）

- ~~DNP3 主站（TCP 链路 + Class 0 读取）与主动采集器~~（2026-12-17，证据：新增 `Dnp3Setting` / `Dnp3Master` / `Dnp3ActiveCollector` + 索引；`Dnp3ActiveCollectorPortalTest` 3/3 在进程内真实 outstation（stepfunc，TCP 127.0.0.1）上读 Class 0，断言 `binary[0]=true`、`analog[2]=220.5`、全量输出与非法点位 fail-fast；Windows 原生库真实加载；模块 `mvn -o test` BUILD SUCCESS）

## 5. 任务：进行中

- 真实 DNP3 设备联调（链路地址、Class 0 变体、时标质量）：需要可用终端，当前无。

## 6. 任务：未完成

- 控制命令（Select/Operate）、时间同步、文件传输：按需另立能力，不在只读采集器里伪造。
- 串口 RTU 链路与 TLS：需要额外配置与凭据，未实现。
- 主动上报（unsolicited）消费：若后续要事件驱动采集，需要订阅语义与位点，未实现。

## 7. 上下文说明（大任务后必更新）

- 关键类：`Dnp3Setting`（host/port/masterAddress/outstationAddress/timeout、`endpoint()`、`validate()`）、`Dnp3Master`（`Runtime` + `MasterChannel` + `AssociationId`；`connect` 等 `CONNECTED` 闩锁、`readClass0` 经 `readWithHandler`、`close` 关闭通道与运行时）、`Dnp3ActiveCollector`（保持一条有状态链路，每轮读 Class 0，按点位筛选，失败按轮计数）。
- 当前有效口径：地址缺省主站 1 / 从站 10、端口 20000；关联只开 Class 0 启动扫描、关 unsolicited；点位 `type` 接受 `binary/analog/counter` 与 `bi/ai` 别名；不配 `points` 输出全部点。
- 易踩坑：
  - **模拟量精度由静态变体决定**：缺省变体按 32 位整数编码，`220.5` 会读成 `220.0`。要小数必须把点位的 `staticVariation` 设成 `GROUP30_VAR5`（float32）或 `VAR6`（float64），这不是读取端缺陷。
  - stepfunc 的 `AssociationInformation` / `OutstationApplication` 等回调是**接口**（不是可有可无的监听器），测试侧用动态代理按返回类型给默认值；生产侧不实现控制命令，但必须提供占位，否则 `addAssociation` 失败。
  - 原生库随 jar 分发（`x86_64-pc-windows-msvc/dnp3_ffi_java.dll` 等），首次加载会解压到临时目录；`java.io.tmpdir` 不可写时会在 `Runtime` 构造期失败。
  - `ConnectStrategy` 的延迟字段必须显式赋值（`withMinConnectDelay/withMaxConnectDelay/withReconnectDelay`），否则原生侧断言空值。
  - joou 类型在 `org.joou`（`UShort`/`UByte`/`ULong`/`UInteger`），不是 `io.stepfunc.dnp3` 包；`Counter.value` 是 `UInteger`，需要 `longValue()`。
- 最近一次结论：协议往返与采集投递在进程内真实 outstation 上通过（3/3），Windows 原生库可用；真机未实测，README 已如实标注。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
