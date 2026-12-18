# utils-support-datalake-sink-opcua-starter

模块：utils-support-datalake-sink-opcua-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-opcua-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：基于 Eclipse Milo 的 OPC UA 客户端（`SecurityPolicy=None`、匿名/用户名口令），并向数据湖提供主动采集器（别名 `opcua`）。
- 依赖方向：上游 `utils-support-common-starter`（SPI/工具）与 `org.eclipse.milo:sdk-client`；下游数据湖宿主运行时显式引入 `utils-support-datalake-sink-starter`（本模块以 `provided` 引用采集契约）。
- 边界：本模块归 OPC UA 会话与读取、轮询采集；不归管线映射/清洗/落库（在管线与 Sink），不实现写节点/方法调用/订阅，不提供被动采集器（本进程不作 OPC UA 服务端）。
- 装配入口：`META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`（`opcua=`）；无 Spring 自动配置。
- 协作契约：`ActiveCollector` / `ConfigurableCollector` / `DataHandler`；`OpcUaClient` 可独立作为协议客户端使用。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 连接 `opc.tcp://` 端点并挑选 None 策略完成握手（匿名） | 支持 | `OpcUaClient.connect`；`OpcUaActiveCollectorPortalTest` 进程内真实服务端往返 |
| 用户名口令身份 | 支持 | `OpcUaSetting#hasCredentials` + `UsernameProvider`；未在真实服务端策略下实测 |
| 单点读取 Value 属性（保留状态码与时间戳） | 支持 | `OpcUaClient.readValue`；测试断言 `42.5` / `line-1` / `GOOD` |
| 批量读取（一次请求多节点） | 支持 | `OpcUaClient.readValues`；采集器每轮走批量 |
| 主动采集（点位表轮询 + 短会话，投递管线） | 支持 | `OpcUaActiveCollector`；测试 3/3 |
| Bad 状态码按行透出（`status`/`statusCode`） | 支持 | 测试：未知节点返回非零 `BAD` 且不抛异常 |
| 加密/签名端点（Basic256Sha256 等） | 不支持 | 需要证书保管与信任链，超出内网采集定位 |
| 写节点 / 方法调用 / 订阅（MonitoredItem）/ 历史读 | 不支持 | 未实现 |
| 被动采集（本进程作为 OPC UA 服务端） | 不支持 | 服务端需要证书、地址空间与订阅管理，本模块未实现 |
| 真实 PLC/DCS 设备兼容性 | 未实测 | 只用进程内 Milo 服务端做过协议往返，未连真机 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | opcua | `com.chua.opcua.support.OpcUaActiveCollector` | utils-support-datalake-sink-opcua-starter | 支持 | 索引 `META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector`；`OpcUaActiveCollectorPortalTest` 3/3 |
| `com.chua.datalake.support.spi.collection.PassiveCollector` | - | -（不提供） | - | 不支持 | 本模块不作 OPC UA 服务端，见 §2 |

## 4. 任务：已完成

- ~~归入数据湖并更名：network → datalake-parent/`utils-support-datalake-sink-opcua-starter`~~（2026-12-17，证据：`mvn -o compile` EXIT=0、datalake 父 POM validate EXIT=0）

- ~~OPC UA 客户端（Milo，None 策略，单点/批量读）与主动采集器~~（2026-12-17，证据：新增 `OpcUaSetting` / `OpcUaClient` / `OpcUaActiveCollector` + 索引；`OpcUaActiveCollectorPortalTest` 3/3 在进程内真实 OPC UA 服务端（Milo SDK Server，127.0.0.1 随机端口）上读取 Double 42.5、String line-1、未知节点 BAD，及无点位/非法 nodeId fail-fast；模块 `mvn -o test` BUILD SUCCESS）

## 5. 任务：进行中

- 真实设备联调（厂商地址空间差异、会话/订阅上限、用户名口令策略匹配）：需要可用 OPC UA 设备，当前无。

## 6. 任务：未完成

- 加密端点与证书管理（Basic256Sha256 / X509 身份）：需要证书生命周期设计，另立能力。
- 写节点、方法调用、订阅（COV 等价能力）：若后续需要，按协议能力单独实现，不在采集器里伪造。
- DNP3 采集器：按协议另立 starter（同批计划，未开始）。

## 7. 上下文说明（大任务后必更新）

- 关键类：`OpcUaSetting`（endpoint/timeout/username/password、`validate()`）、`OpcUaClient`（Milo `OpcUaClient.create` + 端点选择器 + 身份注入，单点/批量读、`close` 关闭会话）、`OpcUaActiveCollector`（点位表、短会话轮询、按行透出状态码，`toRow`/`normalize` 处理 Variant 值）。
- 当前有效口径：每轮新建会话并关闭；单点 Bad 不算通信失败；`interval` 缺省 5000ms；`timeout` 同时用于连接、请求与等待结果；`nodeId` 用 Milo `NodeId.parse` 校验。
- 易踩坑：
  - 本模块类名与 Milo 的 `OpcUaClient` **同名**，类内引用 Milo 类型必须写全限定名（`import` 同名会编译失败）。
  - `OpcUaClient.create(String)` 的缺省端点选择在服务端只有单一端点时可用；本模块显式挑选 `SecurityPolicy.None`，并在没有 None 端点时回落第一个端点（随后通常因安全策略不匹配失败，属预期）。
  - 进程内 Milo 服务端需要 `javax.xml.bind.DatatypeConverter`（JDK 11+ 已移除），测试期用 `javax.xml.bind:jaxb-api` 补齐；缺它会以 `NoClassDefFoundError` 在 `OpcUaNamespace.loadNodes` 处失败。
  - 内联 `new ExpandedNodeId(nodeId, namespaces)` 不存在该构造器；用 `nodeId.expanded()`。JDK 25.0.3 对「构造器不匹配」的 `new` 表达式在 flow 分析里会抛 NPE 而不是给出正常诊断，排查时要先 `javap` 核对构造签名。
- 最近一次结论：协议往返与采集投递在进程内真实 OPC UA 服务端上通过（3/3）；真机与加密端点未实测，README 已如实标注。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
