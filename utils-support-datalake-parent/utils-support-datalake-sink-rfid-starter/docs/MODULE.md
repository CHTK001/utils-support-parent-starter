模块：utils-support-datalake-sink-rfid-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-rfid-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：RFID 读写器门面 SPI 与双通道客户端（TCP/串口）、频段编解码扩展点，以及接入数据湖的主动采集器（含甲烷传感器解析层）；引入即获得盘存/读/写/锁的完整读写能力。
- 依赖方向：上游依赖 utils-support-common-starter（SPI 发现）、jSerialComm（串口）；utils-support-datalake-sink-modbus-starter 与 utils-support-datalake-sink-starter 均为 provided 契约（本模块源码直接引用，不传递给消费方）；下游为宿主进程按需引入（数据湖宿主装本模块后 `/spi?kind=collector` 即出现 rfid/methane）。
- 边界：归属本模块的是读写器连接、帧编解码、盘存/读写语义、甲烷寄存器/上报帧语义解析与采集调度；不归属标签主数据台账、业务规则与管线编排（归数据湖服务运行时与上层业务），不直连任何业务表。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.rfid.support.RfidReader`、`...RfidCodec`、`...MethaneParser`、`com.chua.datalake.support.spi.collection.ActiveCollector` 四份。
- 协作契约（与相邻模块）：向上消费 `ActiveCollector`/`ConfigurableCollector`/`DataHandler` 契约投递信封；向下经 `RfidReader.create(setting)` 门面取通道实现，按频段经 `RfidCodec` 取编解码（同包/索引双路径，名称大写规范化，取不到回落 text）；甲烷通道经 `ModbusClient` 门面读寄存器，语义归一走 `MethaneParser` SPI（`modbus/ethernet` 内置 + `script` 脚本模式）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| UHF EPC Gen2 盘存（TCP 通道） | 支持 | `RfidTcpClient` + `TextRfidCodec`；门户测试 `RfidActiveCollectorPortalTest` 真实回环 |
| HF ISO15693 / ISO14443 / LF 125kHz | 降级 | 频段枚举与编解码 SPI 已预留，当前无专用二进制编解码实现，走通用文本编解码回落；真实设备口径待接 |
| 串口通道（RS232/RS485） | 未实测 | `RfidSerialClient`（jSerialComm）已编译，未接真实串口读写器验证 |
| 盘存附带 TID | 支持 | `RfidReadRequest.includeTid` → 文本协议 `tid=1` → `RfidTag.tid`，门户测试覆盖 |
| 读用户区 | 支持 | `readTag` + `userBank/userAddress/userWordCount`，门户测试覆盖 |
| 写用户区 | 支持 | `writeTag`（`WR` 命令 + ACK 解码），门户测试假读写器回 ACK 覆盖协议路径（未接真机） |
| 锁定标签区 | 支持 | `lockTag` 拒绝 `OPEN` 范围，`LOCK` 命令 + ACK 解码 |
| 数据湖主动采集（`type=rfid`） | 支持 | `RfidActiveCollector` 注册 ActiveCollector 索引；门户测试真实 TCP 回环断言投递行 |
| 跨轮去重（dedupe） | 支持 | 签名 `epc|tid|rssi|ant`，`seen` 集合跨轮跳过重复行 |
| 甲烷轮询解析（`type=methane`，寄存器通道） | 支持 | `EthernetMethaneParser` 读 0000H/0001H/0006H 三项（×0.1）；门户测试真 Modbus 从站回环断言 18.9ppm/17.5℃/25.4%RH |
| 甲烷上报解析（`fe dc` 帧长连接） | 支持 | 上报帧前两路温湿度归一（CH4 路位说明书未定，只走轮询口径、不臆测）；门户测试真 socket 发 §5.4 示例帧断言 -10.1℃/65.8%RH |
| 甲烷脚本解析（`parserScript` 两模式） | 支持 | `ScriptMethaneParser`：script 走 `ScriptFlow` 每轮执行、bean 走 `ScriptMarker` 造一次实例认 Supplier/Callable/collect|fetch|poll|rows|parse 与闭包 call；门户测试 groovy 真链路两式断言 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.rfid.support.RfidReader | rfid-tcp / tcp | com.chua.rfid.support.client.RfidTcpClient | utils-support-datalake-sink-rfid-starter | 支持 | 索引登记 + `@Spi`；门户测试经门面取用 |
| com.chua.rfid.support.RfidReader | rfid-serial / serial / rs485 | com.chua.rfid.support.client.RfidSerialClient | utils-support-datalake-sink-rfid-starter | 未实测 | 索引登记 + `@Spi`；无真串口验证 |
| com.chua.rfid.support.RfidCodec | text / generic-text | com.chua.rfid.support.codec.TextRfidCodec | utils-support-datalake-sink-rfid-starter | 支持 | 索引登记 + `@Spi`；门户测试编解码覆盖 |
| com.chua.rfid.support.MethaneParser | modbus / ethernet / methane | com.chua.rfid.support.parser.EthernetMethaneParser | utils-support-datalake-sink-rfid-starter | 支持 | 索引登记 + `@Spi`；门户测试寄存器与上报帧双通道断言 |
| com.chua.rfid.support.MethaneParser | script | com.chua.rfid.support.parser.ScriptMethaneParser | utils-support-datalake-sink-rfid-starter | 支持 | 索引登记 + `@Spi("script")`；门户测试 groovy 纯脚本轮询/上报两式断言（引擎未装配时跳过标未实测） |
| com.chua.datalake.support.spi.collection.ActiveCollector | rfid | com.chua.rfid.support.collector.RfidActiveCollector | utils-support-datalake-sink-rfid-starter | 支持 | 索引登记 + `@Spi("rfid")`；门户测试投递断言 |
| com.chua.datalake.support.spi.collection.ActiveCollector | methane | com.chua.rfid.support.collector.MethaneActiveCollector | utils-support-datalake-sink-rfid-starter | 支持 | 索引登记 + `@Spi("methane")`；门户测试轮询/上报/脚本三路断言 |
| com.chua.datalake.support.spi.collection.ActiveCollector | -（消费） | - | utils-support-datalake-sink-rfid-starter | 支持 | 采集器实现 `ActiveCollector` + `ConfigurableCollector`，`DlServiceRuntime` 按名创建并 `configure` 后 `start(0)` |
| com.chua.rfid.support.RfidReader | -（消费） | - | utils-support-datalake-sink-rfid-starter | 支持 | `RfidReader.create` 与采集器 `createReader` 经 `ServiceProvider` 按名取实现 |

## 4. 任务：已完成

- ~~归入数据湖并更名：network → datalake-parent/`utils-support-datalake-sink-rfid-starter`~~（2026-12-17，证据：`mvn -o compile` EXIT=0、datalake 父 POM validate EXIT=0）

- ~~新增 utils-support-datalake-sink-rfid-starter（门面+双通道+编解码+采集器）与 SPI 索引登记、父 POM 模块登记~~（2026-12-14，证据：`mvn -o -pl utils-support-datalake-sink-rfid-starter compile`、门户测试 `RfidActiveCollectorPortalTest`）
- ~~P3C 逐文件深度审查修复 MethaneActiveCollector 经典线程池工厂~~（2026-12-14，证据：`Executors.newCachedThreadPool` 改显式 `ThreadPoolExecutor(0, MAX, 60s, SynchronousQueue, datalake-methane-push 守护工厂)`，编码 BOM=0/UTF8=OK/FFFD=0；待模块编译输出回填）
- ~~依赖瘦身：modbus/datalake 契约 optional→provided~~（2026-12-14，证据：`mvn -o -llr clean compile` EXIT=0；两契约本模块源码直接引用，转 provided 不传递）
- ~~甲烷内置解析器（EthernetMethaneParser）与 MethaneParser SPI、MethaneActiveCollector 双通道接入~~（2026-12-14，证据：门户测试 `MethaneActiveCollectorPortalTest` 真 Modbus 从站 + 真 socket 示例帧，5 项含脚本两式全过）
- ~~解析脚本模式：RowParser/MethaneParser 同走 ScriptProvider+ScriptMarker 两模式与三键配置~~（2026-12-14，证据：sink `ScriptParserPortalTest` 2 项真跑、rfid 甲烷脚本轮询/上报/bean 三路真跑，`MethaneActiveCollectorPortalTest` 6 项全过）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 串口通道真实读写器验证（前置：备 RS232/RS485 读写器后跑回环记录）
- HF/LF 频段专用二进制编解码（前置：选定真实设备协议手册）
- LLRP 等厂商二进制协议编解码（前置：目标厂商 SDK/协议文档）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`RfidReader`（门面）、`RfidSetting`/`RfidTransport`/`RfidBand`、`TextRfidCodec`、`RfidTcpClient`/`RfidSerialClient`、`RfidActiveCollector`、`MethaneParser`/`EthernetMethaneParser`/`ScriptMethaneParser`、`MethaneActiveCollector`、模型 `RfidTag`/`RfidReadRequest`/`RfidWriteRequest`/`RfidLockScope`/`MethaneReading`。
- 当前有效口径：分层同 Modbus——utils 底层门面 SPI + 独立采集器注册到 datalake 的 ActiveCollector 索引，HTTP 端点归 DlServiceRuntime（宿主装配），本模块不建 spring 业务模块；频段与传输正交，编解码按频段取、取不到回落 `text`；行协议 `INV/READ/WR/LOCK` + `OK/ERR/END` 是模块内通用口径，真实厂商二进制协议须新写 `RfidCodec` 实现替换，不得在文本类里猜。解析一律归解析层（`RfidCodec`/`MethaneParser`），采集器只搬运；脚本模式三键 `parserScript/parserEngine/parserMode` 与行解析同口径，`parserScript` 非空优先于具名解析器。
- 易踩坑：SPI 名称规范化为大写，按小写断言必假红；`getExtension` 未命中静默回落默认实现（本模块无默认，编解码回落走显式 `text`）；新建模块须同时登记父 POM `<module>`、索引与 `docs/MODULE.md`，漏任一处都是「编译绿但运行期不可见」；Groovy 脚本入参是展开的绑定变量（Map 键逐个暴露）不是裸 `input.xxx`，脚本里直接用展开键或 `context` 整表；已编译：甲烷上报帧 CH4 路位说明书未定，只归温湿度两路，勿臆测补齐。
- 最近一次大任务结论：2026-12-14 落地甲烷内置解析与脚本解析两模式（轮询寄存器 + 上报帧双通道、纯脚本与 bean 双式），门户测试 5 项含脚本两式全过；串口真机与 HF/LF 二进制编解码未实测（见 §6）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
