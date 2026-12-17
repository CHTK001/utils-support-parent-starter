# utils-support-datalake-sink-bacnet-starter

> BACnet/IP（BVLC + NPDU + APDU）客户端与数据湖主动采集器。**不依赖第三方 BACnet 库**：
> Who-Is/I-Am、ReadProperty（Confirmed-REQ → ComplexACK）与应用标签解码全部本模块自带。
> 版本 `4.0.0.51`，编译目标 JDK 25，根包 `com.chua.bacnet.support`。

## 能做什么 / 不做什么

| 能做 | 不做 |
|---|---|
| 设备发现：广播 Who-Is，窗口内收集 I-Am（设备实例号） | BACnet 路由（DNET/SNET 跨网段） |
| 单播 ReadProperty：对象类型/实例 + 属性（presentValue / objectName / statusFlags） | WriteProperty / 写优先（写设备属性） |
| 解码布尔、无符号/有符号整数、实数、双精度、八位串、字符串、枚举、对象标识 | COV 订阅与服务端能力（本进程作为 BACnet 设备对外提供对象） |
| 以 `ActiveCollector`（别名 `bacnet`）按点位轮询并投递管线 | 分段/分块传输、专有属性 |

## 用法

### 客户端

```java
import com.chua.bacnet.support.BacnetClient;
import com.chua.bacnet.support.BacnetSetting;

try (BacnetClient client = new BacnetClient(BacnetSetting.of("192.168.1.30").setTimeout(1500))) {
    client.open();
    System.out.println(client.whoIs());                                  // 设备实例号列表
    Object v = client.readProperty(BacnetClient.OBJECT_ANALOG_INPUT, 1,
            BacnetClient.PROP_PRESENT_VALUE);                            // 42.5f 之类
}
```

### 主动采集（datalake）

```json
{"type":"bacnet","kind":"active","sources":["bacnet-line1"],"config":{
  "host":"192.168.1.30","port":47808,"interval":5000,
  "points":[
    {"name":"供温","objectType":"analogInput","instance":1,"property":"presentValue"},
    {"name":"阀门","objectType":"analogOutput","instance":2,"property":"presentValue"}
  ]}}
```

配置键：`host`、`port`（47808）、`timeout`（3000ms）、`interval`（5000ms）、`source`（缺省 `bacnet`）、`points`。
点位：`name`、`objectType`（`analogInput`/`analogOutput`/`analogValue`/`binaryInput`/`binaryOutput`/`binaryValue`/`device`，缺省 analogInput）、`instance`、`property`（`presentValue`/`objectName`/`statusFlags`，缺省 presentValue）。

每轮新建 UDP socket（短连接）；单点失败只计失败并继续其它点。

## SPI

| 接口 | 别名 | 实现 |
|---|---|---|
| `com.chua.datalake.support.spi.collection.ActiveCollector` | `bacnet` | `com.chua.bacnet.support.BacnetActiveCollector` |

注册文件：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`。

## 测试与已实测边界

`BacnetActiveCollectorPortalTest`（3/3）在本机起一个**最小 BACnet/IP 设备**（Who-Is→I-Am、ReadProperty→ComplexACK），
与本模块客户端走真实 UDP：analogInput 1 的 presentValue 解码为 `42.5f` 并投递到映射管线；`whoIs()` 发现设备实例号 1；无点位启动期 fail-fast。

**未实测**：真实 BACnet 设备（网关/控制器）、COV 订阅、WriteProperty、分段传输、跨网段路由；被动采集未实现。

## 构建

```bash
mvn -o -f pom.xml clean install
```

依赖：`com.chua:utils-support-common-starter`；`utils-support-datalake-sink-starter`（provided）；测试态 `junit-jupiter`。
