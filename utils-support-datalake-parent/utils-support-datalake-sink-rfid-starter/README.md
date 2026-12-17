# utils-support-datalake-sink-rfid-starter

> RFID 读写器门面 SPI 与双通道客户端（TCP/串口）、频段编解码扩展点，以及接入数据湖的主动采集器（含甲烷传感器解析层）。当前版本 4.0.0.51，编译目标 JDK 25，根包 `com.chua.rfid.support`。

## 目录

- [它是什么 / 不是什么](#它是什么--不是什么)
- [核心 API 与速查表](#核心-api-与速查表)
- [快速开始](#快速开始)
- [配置项（RfidSetting）](#配置项rfidsetting)
- [SPI 扩展点](#spi-扩展点)
- [数据湖主动采集](#数据湖主动采集)
- [构建与依赖](#构建与依赖)
- [边界（这些能力不在本模块）](#边界这些能力不在本模块)

## 它是什么 / 不是什么

| 是 | 不是 |
|---|---|
| RFID 门面客户端：盘存、读用户区、写用户区、锁定标签区，统一走 `RfidReader` SPI | Spring Boot Starter：本模块无自动配置类，端点归数据湖宿主（`DlServiceRuntime`）装配 |
| TCP 与串口（RS232/RS485）双通道实现，频段与传输正交选择 | 标签主数据台账、业务规则与管线编排（归数据湖服务运行时与上层业务） |
| 频段抽象（UHF EPC Gen2、HF ISO15693/14443、LF 125kHz）与 `RfidCodec` 编解码扩展点 | LLRP 等厂商二进制协议编解码（须新写 `RfidCodec` 实现替换，见边界） |
| 甲烷传感器语义解析（`MethaneParser` SPI）：轮询寄存器与私有上报帧长连接双通道，含脚本解析两模式 | 直连任何业务表 |

## 核心 API 与速查表

客户端接口 `RfidReader`（`com.chua.rfid.support.RfidReader`，`AutoCloseable`）：

| 方法 | 语义 | 约束 |
|---|---|---|
| `inventory(RfidReadRequest)` | 盘存当前射频场内的标签（多读合并） | 返回空列表表示本轮无标签，不抛异常 |
| `readTag(RfidReadRequest)` | 读单个标签用户区（可选附带 TID） | 无标签或对端错误时抛 `RfidException` |
| `writeTag(RfidWriteRequest)` | 写单个标签用户区 | 同上 |
| `lockTag(RfidWriteRequest, RfidLockScope)` | 锁定标签存储区（不可逆） | `OPEN` 范围直接拒绝 |

速查表（最常查的入口）：

| 需求 | 入口 |
|---|---|
| 创建读写器（按配置传输自动选择实现） | `RfidReader.create(RfidSetting)` |
| 盘存（含 TID） | `reader.inventory(RfidReadRequest.inventoryOnly(band, true))` |
| 读用户区 | `reader.readTag(new RfidReadRequest(band, epc, ant, tid, bank, addr, words, pwd))` |
| 写用户区（Hex 数据） | `RfidWriteRequest.ofHex(band, epc, bank, addr, dataHex)` |
| 串口配置 | `RfidSetting.ofSerial("COM3").setBaudRate(115200)...` |
| 区分通信失败与对端错误码 | `RfidException#getErrorCode()` / `RfidException#describe(code)` |
| 甲烷读数解析 | `MethaneParser.parseRegisters(...)` / `parseFrame(...)` |

## 快速开始

### 1. 添加依赖

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-datalake-sink-rfid-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

甲烷轮询与数据湖采集为契约依赖（`provided`，不传递）：宿主须同时装配 `utils-support-datalake-sink-modbus-starter`（寄存器门面）、`utils-support-datalake-sink-starter`（采集契约）与对应脚本引擎（脚本解析时）。

### 2. TCP 盘存

```java
import com.chua.rfid.support.RfidReader;
import com.chua.rfid.support.RfidSetting;
import com.chua.rfid.support.model.RfidReadRequest;
import com.chua.rfid.support.model.RfidTag;

import java.util.List;

RfidSetting setting = RfidSetting.of("192.168.1.10", 4001)
        .setBandName("UHF_EPC_GEN2");
try (RfidReader reader = RfidReader.create(setting)) {
    reader.connect();
    List<RfidTag> tags = reader.inventory(RfidReadRequest.inventoryOnly(null, true));
    for (RfidTag tag : tags) {
        System.out.println(tag.epc() + " rssi=" + tag.rssiDbm() + " ant=" + tag.antennaId());
    }
}
```

### 3. 串口通道

```java
RfidSetting serial = RfidSetting.ofSerial("COM3")
        .setBaudRate(115200)
        .setBandName("UHF_EPC_GEN2");
try (RfidReader reader = RfidReader.create(serial)) {
    reader.connect();
    // 与 TCP 同一门面调用（频段编解码在实现内按配置取）
}
```

## 配置项（RfidSetting）

| 配置 | 默认 | 说明 |
|---|---|---|
| `host` / `port` | `127.0.0.1` / `4001` | TCP 通道地址（通用文本协议占位口，真实设备以厂商口径为准） |
| `transport` | `TCP` | `TCP` 或 `SERIAL`，决定通道实现 |
| `band` | `UHF_EPC_GEN2` | `RfidBand`，或经 `setBandName(...)` 按名设置 |
| `power` | `0` | 读功率原值（0 表示不下发，交设备默认） |
| `antennaMask` | `0` | 天线掩码（0 表示全天线） |
| `connectTimeout` / `readTimeout` | `5000` / `3000`（毫秒） | 连接与读超时 |
| `retries` | `0` | 失败重试次数（不含首次；仅对通道异常与对端忙重试） |
| `portName` / `baudRate` / `dataBits` / `stopBits` / `parity` | — / `115200` / `8` / `1` / `0` | 串口通道参数 |

所有 setter 返回 `this`，便于链式配置；`validate()` 按传输方式校验并抛可读异常。

## SPI 扩展点

| SPI 接口 | 别名 | 实现类 | 说明 |
|---|---|---|---|
| `com.chua.rfid.support.RfidReader` | `rfid-tcp` / `tcp` | `com.chua.rfid.support.client.RfidTcpClient` | TCP 通道（默认，行协议） |
| `com.chua.rfid.support.RfidReader` | `rfid-serial` / `serial` / `rs485` | `com.chua.rfid.support.client.RfidSerialClient` | 串口通道（jSerialComm，静默间隙判帧） |
| `com.chua.rfid.support.RfidCodec` | `text` / `generic-text` | `com.chua.rfid.support.codec.TextRfidCodec` | 通用文本行协议（`INV/READ/WR/LOCK` + `OK/ERR/END`），TCP 与串口共用 |
| `com.chua.rfid.support.MethaneParser` | `modbus` / `ethernet` / `methane` | `com.chua.rfid.support.parser.EthernetMethaneParser` | 以太网甲烷传感器内置解析（说明书 Ver1.0 口径） |
| `com.chua.rfid.support.MethaneParser` | `script` | `com.chua.rfid.support.parser.ScriptMethaneParser` | 脚本甲烷解析（ScriptFlow 纯脚本 + ScriptMarker bean 两模式） |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | `rfid` | `com.chua.rfid.support.collector.RfidActiveCollector` | RFID 盘存主动采集器 |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | `methane` | `com.chua.rfid.support.collector.MethaneActiveCollector` | 甲烷轮询 + 上报双通道主动采集器 |

取用口径：门面与采集器都经 `com.chua.common.support.spi.ServiceProvider` 按名取实现（名称规范化为大写，取不到回落缺省并写明）；新增厂商 = 新增一个实现 + 索引一行，门面与采集器不改。

编解码回落：按频段取 `RfidCodec`，取不到回落通用文本编解码 `text`。行协议是模块内通用口径，真实厂商二进制协议（LLRP 等）须新写 `RfidCodec` 实现替换，不要在文本类里猜测。

## 数据湖主动采集

宿主装本模块后，`/spi?kind=collector` 即出现 `rfid` 与 `methane` 两个主动采集器。

**RFID 盘存（`type=rfid`）**：周期盘存并把标签行投递到管线（`_rfid_epc/_rfid_band/_rfid_antenna` 元信息 + 标签字段展开），`dedupe=true` 时跨轮未再读到的标签不再重复投递。

```json
{"type":"rfid","kind":"active","sources":["gate-1"],"config":{
  "transport":"tcp","host":"192.168.1.10","port":4001,"band":"UHF_EPC_GEN2",
  "includeTid":true,"dedupe":false,"interval":1000}}
```

**甲烷（`type=methane`）**：`mode` 三档——`poll` 经 Modbus 门面读寄存器（一次读 7 个覆盖 0000H 湿度/0001H 温度/0006H CH4，倍率 ×0.1）、`push` 起服务端 socket 收私有上报帧（`fe dc` + 版本 + 设备 ID + 数据长度 + 类型，温湿度两路 4 字节大端有符号）、`both` 双路并行。

```json
{"type":"methane","kind":"active","sources":["ch4-1"],"config":{
  "mode":"both","host":"192.168.1.20","port":502,"unitId":1,
  "listenPort":18090,"parser":"modbus","interval":1000}}
```

**脚本解析（三键，与行解析同口径）**：任一解析器配 `parserScript`（路径或内联源码）优先于具名解析器直走脚本；`parserEngine`（缺省 `java`）、`parserMode`（`script` 每轮经 ScriptFlow 执行，`bean`/`glue` 经 ScriptMarker 只造一次实例后调入口）。脚本异常原样上抛计失败，不静默回落。Groovy 入参是展开的绑定变量（Map 键逐个暴露）加 `context` 整表，脚本里直接用展开键（如 `lines`、`registers`、`payload`）。

## 构建与依赖

```bash
mvn -o -f utils-support-datalake-sink-rfid-starter/pom.xml test -Dmaven.test.skip=false -DskipTests=false
```

| 依赖 | 范围 | 提供什么 |
|---|---|---|
| `utils-support-common-starter` | compile | SPI 发现（`ServiceProvider`）、脚本底座（`ScriptFlow`/`ScriptMarker`） |
| `com.fazecast:jSerialComm` | compile | 串口枚举与同步读写 |
| `utils-support-datalake-sink-modbus-starter` | provided | 甲烷轮询通道的寄存器门面（不传递，宿主装配） |
| `utils-support-datalake-sink-starter` | provided | 数据湖采集契约（不传递，宿主装配） |
| `utils-support-groovy-starter` | test | 脚本解析门户测试的 groovy 引擎（仅测试期） |

## 边界（这些能力不在本模块）

- 串口通道真机验证：`RfidSerialClient` 已编译，未接真实 RS232/RS485 读写器验证（前置：备真机后跑回环记录）。
- HF ISO15693/14443、LF 125kHz 专用二进制编解码：频段枚举与编解码 SPI 已预留，当前无专用实现，走通用文本编解码回落（前置：选定真实设备协议手册）。
- LLRP 等厂商二进制协议：须新写 `RfidCodec` 实现替换（前置：目标厂商 SDK/协议文档）。
- 甲烷上报帧 CH4 路位：说明书 §5.4 只确认前两路为温度/湿度，CH4 在轮询通道取寄存器 0006H；上报通道不臆测补齐。
