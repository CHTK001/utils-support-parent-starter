# utils-support-datalake-sink-dnp3-starter

> 基于 stepfunc dnp3（Rust 原生绑定）的 DNP3 主站与数据湖主动采集器。版本 `4.0.0.51`，编译目标 JDK 25，根包 `com.chua.dnp3.support`。
> 只做 DNP3 over TCP 的主站读取；串口 RTU、TLS、控制命令（Select/Operate）、时间同步与文件传输不在本模块范围。

## 能做什么 / 不做什么

| 能做 | 不做 |
|---|---|
| 建立 DNP3 TCP 链路（链路层确认、重连策略、关联 association） | 串口（RTU）链路、TLS 链路 |
| 读 Class 0 静态数据：二进制输入、模拟量输入、计数器（含时标） | 控制命令（Select/Operate）、时间同步、文件传输、主动上报（unsolicited）消费 |
| 以 `ActiveCollector`（别名 `dnp3`）按间隔读 Class 0 并投递管线，可按点位筛选 | 被动采集：DNP3 从站（outstation）语义是「主站来读我」，不是「设备写我方」 |

## 用法

### 主站

```java
import com.chua.dnp3.support.Dnp3Master;
import com.chua.dnp3.support.Dnp3Setting;

Dnp3Setting setting = Dnp3Setting.of("192.168.1.40")
        .setPort(20000)
        .setMasterAddress(1)
        .setOutstationAddress(10)
        .setTimeout(5000);

try (Dnp3Master master = new Dnp3Master(setting)) {
    master.connect();
    master.readClass0().forEach(row -> {
        // {"type":"binary","index":0,"value":true,"flags":1}
        // {"type":"analog","index":2,"value":220.5,"flags":1}
    });
}
```

`connect()` 会等待链路进入 `CONNECTED`（超时抛 `IOException`）；`readClass0()` 一次读完整 Class 0，返回按点编码的行。

### 主动采集（datalake）

```json
{"type":"dnp3","kind":"active","sources":["dnp3-line1"],"config":{
  "host":"192.168.1.40","port":20000,"masterAddress":1,"outstationAddress":10,
  "interval":5000,"timeout":5000,
  "points":[
    {"name":"总开关","type":"binary","index":0},
    {"name":"母线电压","type":"analog","index":2}
  ]}}
```

配置键：`host`（必填）、`port`（20000）、`masterAddress`（1）、`outstationAddress`（10）、`timeout`（5000ms）、`interval`（5000ms）、`source`（缺省 `dnp3`）、`points`（可省略）。
点位：`name`（行标识）、`type`（`binary`/`analog`/`counter`，也接受 `bi`/`ai`）、`index`（点号）。

- 省略 `points`：输出 Class 0 读到的全部点，行标识为 `<type>[<index>]`。
- 给出 `points`：只输出匹配（`type` + `index`）的点，并用 `name` 作行标识。

投递行字段：`point`、`type`、`index`、`value`、`flags`、`timestamp`（设备给出有效时标时）、`_dnp3_endpoint`、`_dnp3_timestamp`。

通道是有状态链路：启动时建立一次，之后每轮只发一次 Class 0 读；断线由原生层按重连策略处理，单轮读失败计一次轮询失败并继续下一轮。停止时关闭链路与原生运行时。

## SPI

| 接口 | 别名 | 实现 |
|---|---|---|
| `com.chua.datalake.support.spi.collection.ActiveCollector` | `dnp3` | `com.chua.dnp3.support.Dnp3ActiveCollector` |

注册文件：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`。

## 测试与已实测边界

`Dnp3ActiveCollectorPortalTest`（3/3）在进程内起一个**真实 DNP3 从站**（stepfunc outstation，TCP 监听 `127.0.0.1` 随机端口），由采集器走真实链路层/应用层报文读 Class 0：
按点位筛选输出（`binary[0]=true`、`analog[2]=220.5`）、不配点位时输出全部点、非法点位 type 在启动期 fail-fast。
Windows x64 原生库（jar 内 `x86_64-pc-windows-msvc/dnp3_ffi_java.dll`）在本机真实加载并完成往返。

**未实测**：真实 RTU/电网设备、模拟量缺省整数变体的精度差异（本测试显式用 `GROUP30_VAR5` 浮点变体）、控制命令与时间同步。

## 构建

```bash
mvn -o -f pom.xml clean install
```

依赖：`com.chua:utils-support-common-starter`（SPI/工具）；`io.stepfunc:dnp3`（版本由根 POM 单源托管，内含各平台原生库）；
`utils-support-datalake-sink-starter`（provided，采集契约）；测试态 `junit-jupiter`。
