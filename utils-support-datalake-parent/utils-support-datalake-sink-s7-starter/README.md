# utils-support-datalake-sink-s7-starter

> S7comm（ISO-on-TCP / RFC1006）客户端与数据湖主动采集器。**不依赖第三方 S7 库**：TPKT、COTP（CR/CC）、
> Setup Communication 与 Read Var 全部本模块自带。版本 `4.0.0.51`，编译目标 JDK 25，根包 `com.chua.s7.support`。

## 能做什么 / 不做什么

| 能做 | 不做 |
|---|---|
| 连接 S7 PLC（机架/槽位 → 远端 TSAP），完成 COTP 协商与 PDU 参数协商 | 写 PLC（写需要按设备权限与序列号校验，无真机条件下未实现） |
| 读 DB / M / I / Q 区指定字节段（单次 1~200 字节），按 byte/word/int/dint/real 解码 | 符号寻址、SZL 诊断、时间同步 |
| 以 `ActiveCollector`（别名 `s7`）按点位表轮询并投递管线 | 被动采集：S7 设备本身即从站，协议没有「设备写我方」的标准服务端 |

## 用法

### 客户端

```java
import com.chua.s7.support.S7Client;
import com.chua.s7.support.S7Setting;

try (S7Client client = new S7Client(S7Setting.of("192.168.1.20").setRack(0).setSlot(1))) {
    client.connect();
    byte[] raw = client.readDb(1, 0, 4);                        // DB1.DBB0 起 4 字节
    int value = (int) com.chua.s7.support.S7ActiveCollector.decode(raw, "dint");
}
```

### 主动采集（datalake）

```json
{"type":"s7","kind":"active","sources":["s7-line1"],"config":{
  "host":"192.168.1.20","port":102,"rack":0,"slot":1,"interval":5000,
  "points":[
    {"name":"温度","db":1,"address":0,"length":2,"type":"int"},
    {"name":"产量","db":1,"address":2,"length":4,"type":"dint"},
    {"name":"M10","area":"M","address":10,"length":1,"type":"byte"}
  ]}}
```

配置键：`host`、`port`（102）、`rack`（0）、`slot`（1）、`timeout`（3000ms）、`interval`（5000ms）、`source`（缺省 `s7`）、`points`。
点位：`name`（缺省 `p<n>`）、`area`（`DB`/`M`/`I`/`Q`，缺省 DB）、`db`（DB 号）、`address`（起始字节）、`length`（1~200）、`type`（`byte`/`word`/`int`/`dint`/`real`，缺省 `word`）。

每轮短连接（协商 + 读取 + 关闭），不占 PLC 的长连接配额；单点失败只计失败并继续其它点，整轮连不上计一次轮询失败。

## SPI

| 接口 | 别名 | 实现 |
|---|---|---|
| `com.chua.datalake.support.spi.collection.ActiveCollector` | `s7` | `com.chua.s7.support.S7ActiveCollector` |

注册文件：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`。

## 测试与已实测边界

`S7ActiveCollectorPortalTest`（2/2）在本机起一个**最小 S7 应答器**（COTP CC / Setup / Read Var），
与本模块客户端走真实 TCP 往返：DB1 的 word/dint 点位读出 42 并投递到映射管线、raw 为 `002A` / `0000002A`；
无点位时启动期 fail-fast。

**未实测**：真实 S7-300/1200/1500 设备（TSAP 变体、PDU 协商差异、访问权限）、M/I/Q 区真机行为、写能力。

## 构建

```bash
mvn -o -f pom.xml clean install
```

依赖：`com.chua:utils-support-common-starter`（SPI/工具）；`utils-support-datalake-sink-starter`（provided，采集契约）；测试态 `junit-jupiter`。
