# utils-support-datalake-sink-opcua-starter

> 基于 Eclipse Milo 的 OPC UA 客户端与数据湖主动采集器。版本 `4.0.0.51`，编译目标 JDK 25，根包 `com.chua.opcua.support`。
> 只连接 `SecurityPolicy=None` 端点（内网采集定位）；加密/签名端点需要证书与信任链管理，不在本模块范围。

## 能做什么 / 不做什么

| 能做 | 不做 |
|---|---|
| 连接 `opc.tcp://` 端点（挑选 None 策略），匿名或用户名口令身份 | 加密/签名端点（Basic256Sha256 等）、证书签发与信任链管理 |
| 按 `NodeId` 读 Value 属性（单点、批量一次请求），保留状态码与时间戳 | 写节点、调用方法、订阅（MonitoredItem）、历史读取 |
| 以 `ActiveCollector`（别名 `opcua`）按点位表轮询并投递管线 | 被动采集：本模块不作为 OPC UA 服务端接受写入/订阅（未实现） |

## 用法

### 客户端

```java
import com.chua.opcua.support.OpcUaClient;
import com.chua.opcua.support.OpcUaSetting;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;

OpcUaSetting setting = OpcUaSetting.of("opc.tcp://192.168.1.30:4840")
        .setTimeout(5000)
        .setUsername("operator")
        .setPassword("secret");          // 不设置即匿名

try (OpcUaClient client = new OpcUaClient(setting)) {
    client.connect();
    DataValue value = client.readValue("ns=2;s=Line1.Temp");
    boolean good = value.getStatusCode().isGood();
    Object raw = value.getValue().getValue();
}
```

`readValues(List<NodeId>)` 一次请求读多个节点，返回与入参等长的 `DataValue` 列表；异常的 Bad 状态码原样返回、不抛异常。

### 主动采集（datalake）

```json
{"type":"opcua","kind":"active","sources":["opcua-line1"],"config":{
  "endpoint":"opc.tcp://192.168.1.30:4840","interval":5000,"timeout":5000,
  "username":"operator","password":"secret",
  "points":[
    {"name":"温度","nodeId":"ns=2;s=Line1.Temp"},
    {"name":"产量","nodeId":"ns=2;i=1001"}
  ]}}
```

配置键：`endpoint`（必填，`opc.tcp://` 开头）、`timeout`（缺省 5000ms）、`interval`（缺省 5000ms）、`username`/`password`（同时给出才启用用户名认证）、`source`（缺省 `opcua`）、`points`。
点位：`name`（缺省 `p<n>`）、`nodeId`（必填，`ns=<索引>;s=<字符串>` 或 `ns=<索引>;i=<数字>`）。

每轮新建会话、批量读一次、立即关闭，不长期占用服务端会话配额。单点 Bad 状态码写进该行的 `status`/`statusCode` 字段（`GOOD`/`UNCERTAIN`/`BAD`），不算通信失败；整轮连不上或读请求失败才计一次轮询失败。

投递行字段：`point`、`nodeId`、`value`、`status`、`statusCode`、`sourceTime`、`serverTime`、`_opcua_timestamp`。

## SPI

| 接口 | 别名 | 实现 |
|---|---|---|
| `com.chua.datalake.support.spi.collection.ActiveCollector` | `opcua` | `com.chua.opcua.support.OpcUaActiveCollector` |

注册文件：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`。

## 测试与已实测边界

`OpcUaActiveCollectorPortalTest`（3/3）在进程内起一个**真实 OPC UA 服务端**（Milo SDK Server，监听 `127.0.0.1` 随机端口、SecurityPolicy None），由采集器走真实二进制协议读取：
Double 节点读出 `42.5`、String 节点读出 `line-1`、未知节点返回非零 `BAD` 状态码且不抛异常；无点位与非法 `nodeId` 在启动期 fail-fast。
测试期额外引入 `sdk-server` 与 `jaxb-api`（Milo 服务端加载标准 XML 节点集需要 `javax.xml.bind.DatatypeConverter`，JDK 11+ 已移除），二者都是 `test` 作用域，不进生产依赖。

**未实测**：真实 PLC / DCS 设备（厂商地址空间差异、会话与订阅上限）、加密端点、用户名口令在真实服务端上的策略匹配。

## 构建

```bash
mvn -o -f pom.xml clean install
```

依赖：`com.chua:utils-support-common-starter`（SPI/工具）；`org.eclipse.milo:sdk-client`（版本由根 POM 单源托管）；
`utils-support-datalake-sink-starter`（provided，采集契约）；测试态 `junit-jupiter`、`org.eclipse.milo:sdk-server`、`javax.xml.bind:jaxb-api`。
