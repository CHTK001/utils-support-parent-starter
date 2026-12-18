模块：utils-support-dns-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-dns-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：基于 dnsjava 的 DNS 权威服务端与解析客户端，并承载 scatter 的 DNS 发现实现（SPI 别名 `dns`），补齐 common 内置 `simple`/`jndi` 之外的 UDP+TCP、EDNS(0) 能力。
- 依赖方向：上游 `utils-support-common-starter`（契约、`ServerSetting`、scatter `ScatterSetting`/`AbstractScatterDiscovery`/`ScatterDiscoveryProvider`）+ `dnsjava:dnsjava`；下游 = 任何按 SPI 名取 DNS 实现或 `discovery=dns` 的宿主（scatter 核心不依赖本模块）。
- 边界：归属本模块的业务 = DNS 报文编解码适配、内存 zone 应答、按类型查询与记录文本化、**DNS 服务发现（`DnsScatterDiscovery` + `DnsDiscoveryProvider`）**；不归属 = 记录管理 API（`DnsProvider`，归云厂商 starter）、缓存/DNSSEC/AXFR（未实现，见 §6）、scatter 核心的提供者选择与成员表合并（归 common 的 `ScatterBuilder`/`AbstractScatterDiscovery`）。
- 装配入口：无 Spring 自动配置（纯 SPI 实现模块）；`src/main/resources/META-INF/extensions/` 四个索引分别登记 `Server`(`dns`)、`DnsServerProvider`(`dnsjava`)、`DnsResolverProvider`(`dnsjava`)、`ScatterDiscoveryProvider`(`dns`)。
- 协作契约（与相邻模块）：提供 `Server`（经 `AbstractServer`）、`DnsServerProvider`、`DnsResolverProvider`、`ScatterDiscoveryProvider` 实现；消费 common 的 `DnsRecord`/`DnsConfig`/`ServerSetting` 与 scatter 契约。方向固定 `dns-starter → common`；scatter 只认 SPI 名与 `options`（`dns.zone`/`dns.resolver`/`dns.server`/`dns.publisher`/`dns.server-port`/`dns.ttl`）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 权威应答 A/AAAA | 支持 | `DnsServer#toDnsRecord` 与 `DnsPortalTest#serverAndClientRoundTrip`（A 回读 127.0.0.1） |
| 权威应答 CNAME/NS/PTR | 支持 | `DnsServer#toDnsRecord` 构造 `CNAMERecord`/`NSRecord`/`PTRRecord`；门户测试未逐类型覆盖 |
| 权威应答 MX/TXT/SRV/SOA | 支持 | `DnsServer#buildMx`/`chunk`/`buildSrv`/`buildSoa`；SRV 与 TXT 由门户测试真实回读 |
| TXT 超 255 字节分块 | 支持 | `DnsServer#chunk`（按 UTF-8 边界切分）；`DnsPortalTest` 400 字符 TXT 回读一致 |
| UDP + TCP 双传输 | 支持 | `DnsServer#doStart` 同时 bind `DatagramSocket` 与 `ServerSocket`，TCP 按两字节长度前缀分帧 |
| EDNS(0) 与 TC 截断 | 支持 | `DnsServer#handle` 回显 `OPTRecord` 并按 payload 上限截断（512 / ≤1232） |
| 门户 `port(0)` 系统分配 | 支持 | `DnsServer#port` 接受 0，`doStart` 绑定后回写实际端口；`DnsPortalTest#portalPortZeroBindsEphemeral` |
| zone 顶点 SOA 合成 | 支持 | `DnsServer#synthesizeSoa`（未登记 SOA 时应答 SOA 查询） |
| 客户端按类型查询 | 支持 | `DnsClient#resolve`（`Message.newQuery` + `Resolver.send`，非 NOERROR 返回空列表） |
| 客户端实现 common `Client` 契约 | 支持 | `DnsClient implements DnsResolverProvider, Client`：`connect()` 走默认（DNS 无会话），`close()` 释放缓存解析器并置 `usable=false`，再查询懒重建（等价重连）；`DnsPortalTest#clientImplementsCommonClientContract` |
| scatter DNS 发现（SPI `dns`） | 支持 | `DnsDiscoveryProvider`（`supports`=`options["dns.zone"]` 非空，order 5）+ `DnsScatterDiscovery`；`ScatterDnsModeTest` 自发现 1 成员，`DnsScatterTwoNodeTest` 两节点共享同一内嵌 `DnsServer` 双向互见 |
| DNS 类型化构建器（配置在 common，实现在本模块） | 支持 | `com.chua.common.support.scatter.builder.DnsScatterBuilder`（不 import DNS 类型，只写 `dns.*` options）；`DnsScatterBuilderTest` 1/1（dns 模块在类路径时选中 `DnsScatterDiscovery`），参数校验在 common `ScatterBuilderTypedTest` |
| 递归解析 / 上游转发 | 不支持 | 设计排除：本模块只做权威应答；转发由调用方用 `SimpleResolver` 或独立递归器实现 |
| AXFR/IXFR 区域传送 | 不支持 | 未实现；dnsjava `ZoneTransferIn` 可另行接入 |
| RFC 2136 动态更新 | 不支持 | 未实现；dnsjava `Update` 可另行接入 |
| DNSSEC 签名 / 验证 | 不支持 | 未实现；不伪造签名记录 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.common.support.network.server.Server` | `dns` | `com.chua.dns.support.DnsServer` | utils-support-dns-starter | 支持 | 索引 `src/main/resources/META-INF/extensions/com.chua.common.support.network.server.Server`；`DnsPortalTest#serverIsRegisteredInServerFramework` |
| `com.chua.common.support.network.dns.DnsServerProvider` | `dnsjava` | `com.chua.dns.support.DnsServer` | utils-support-dns-starter | 支持 | 索引 `.../network.dns.DnsServerProvider`；`DnsPortalTest#serverAndClientRoundTrip` 取实例并真实应答 |
| `com.chua.common.support.network.dns.DnsResolverProvider` | `dnsjava` | `com.chua.dns.support.DnsClient` | utils-support-dns-starter | 支持 | 索引 `.../network.dns.DnsResolverProvider`；`DnsPortalTest` 真实 UDP 查询 |
| `com.chua.common.support.scatter.discovery.ScatterDiscoveryProvider` | `dns` | `com.chua.dns.support.discovery.DnsDiscoveryProvider` | utils-support-dns-starter | 支持 | 索引 `.../scatter.discovery.ScatterDiscoveryProvider`（与 common 的 seed/udp/route 合并）；`ScatterDnsModeTest` 断言 `getExtension("dns")` 命中并按 `discovery("dns")` 自发现 |
| `com.chua.common.support.network.dns.DnsResolverProvider`（消费） | `jndi` / `dnsjava` | - | utils-support-common-starter / 本模块 | 支持 | `DnsScatterDiscovery#ensureResolver` 按 `options["dns.resolver"]` 经门户创建，缺实现回退 `jndi` |
| `com.chua.common.support.network.dns.DnsProvider`（消费） | 由宿主指定 | - | 云厂商 starter | 未实测 | `DnsScatterDiscovery` 按 `options["dns.publisher"]` 创建；本仓库无真实云凭据，未跑通发布链路 |

## 4. 任务：已完成

- ~~DNS 发现类型化构建器：**配置入口在 common** 的 `com.chua.common.support.scatter.builder.DnsScatterBuilder`（`dnsTcp()`/`dnsUdp()`，只写 `dns.*` options、不 import DNS 类型，`build()` 校验 zone），本模块只提供 SPI 实现~~（2026-12-18，证据：dns 模块全套 `Tests run: 6, Failures: 0, Errors: 0`（`DnsPortalTest` 3 + `DnsScatterBuilderTest` 1 + `DnsScatterTwoNodeTest` 1 + `ScatterDnsModeTest` 1）；参数校验由 common `ScatterBuilderTypedTest` 覆盖。`DnsScatterTwoNodeTest` 让两个 scatter 节点共用同一个内嵌 `DnsServer` 发布各自 `A` 记录，断言双向 seed 收敛，证明 DNS 发现不是「本机表查表」而是真经 DNS 报文）

- ~~新增 `utils-support-dns-starter`：dnsjava 实现 DNS 服务端（Server + DnsServerProvider 双门户，UDP/TCP/EDNS）与解析客户端（DnsResolverProvider）；scatter 的 DNS 发现作为 `ScatterDiscoveryProvider` SPI 实现（别名 `dns`）落户本模块，scatter 核心零 DNS 类型依赖~~（2026-12-17，证据：模块 `mvn -o -q compile` EXIT=0；`DnsPortalTest` 3/3（含门户 `port(0)` 系统分配契约）+ `ScatterDnsModeTest` 1/1（SPI `dns` 命中 + 自发现）；common `ScatterPortalTest` 4/4；`mvn -o install` 后单模块 compile 通过（jar 内含 `DnsServer`/`DnsClient`/`DnsDiscoveryProvider`/`DnsScatterDiscovery` 与 4 份 SPI 索引）；`gen-module-docs.ps1 -Verify` pass=1；编码 BOM=0 / U+FFFD=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- AXFR/IXFR、RFC 2136 动态更新、DNSSEC、DoT/DoH 未实现（原因：超出「权威应答 + 单次查询」定位；前置：明确上层真实需求后再按 dnsjava API 接入）
- 云 DNS 发布通道（`DnsProvider` 按名创建）未跑真实链路（原因：无云 DNS 凭据；前置：提供可用 zone 与 token）
- 客户端未做缓存与重试（原因：缓存属宿主策略，dnsjava `Cache` 由调用方装配）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`DnsServer`（`AbstractServer` + `DnsServerProvider`，SPI `dns`/`dnsjava`）、`DnsClient`（`DnsResolverProvider` + common `Client` 契约，SPI `dnsjava`）、`DnsDiscoveryProvider`（`ScatterDiscoveryProvider`，SPI `dns`）、`DnsScatterDiscovery`（`com.chua.dns.support.discovery`，由 common 迁入）；4 份索引在 `META-INF/extensions`。
- 当前有效口径：`ProtocolType.DNS` 已加；`DnsServerProvider.DNSJAVA` / `DnsResolverProvider.DNSJAVA|JNDI` 为门户常量；**scatter 核心不 import 任何 `network.dns` 类型**，只按 `ScatterDiscoveryProvider` 名/`options` 选择，DNS 参数键为 `dns.zone`/`dns.ttl`/`dns.server-address`/`dns.resolver`/`dns.server`/`dns.publisher`/`dns.server-port`，实例注入键为 `dns.server-instance`/`dns.publisher-instance`。
- 易踩坑：① `DnsServer#doStart` 必须自己回收半绑定的 UDP/TCP 套接字——`AbstractServer.start()` 用 `PortBindRetry` 重试 `doStart`，残留 socket 会让第二次绑定直接失败；② `DnsServerProvider.port(0)` 必须被接受并交给 `DatagramSocket.bind` 走系统分配（门户 javadoc 明确 0 = 系统分配）；绑定后再把实际端口回写 `setting.setPort`，否则 `getPort()` 与日志里的端口不对；③ TXT 单 character-string 上限 255 字节，超长按 UTF-8 字节切块（`DnsServer#chunk`），dnsjava 的 `TXTRecord(..., String)` 不自动分块；④ **`Resolver.setEDNS(int)` 的参数是 EDNS level 不是负载大小**，设负载要写 `setEDNS(0, 4096, 0, (List<EDNSOption>) null)`，传 4096 会导致查询超时（实测）；⑤ `Resolver.send()` 在 3.6.x 是接口 default 方法（`SimpleResolver` 只实现 `sendAsync`），别猜同步重载；⑥ 3.6.x 的 `Record` 取 TTL 是 **`getTTL()`**（大写），`Message.toWire()` 不抛受检 `IOException`（传 `toWire(int)` 才会在超限时抛 `WireParseException`）；⑦ 客户端空列表同时覆盖「查不到」与「上游故障」，不能据此判服务端异常；⑧ **`ScatterDiscoveryProvider` 的 `supports` 必须容忍未注册的 key**（`ScatterSetting.option` 返回 null），且选择顺序 seed(0) &lt; dns(5) &lt; udp(10) &lt; route(MAX) 必须保持，否则 DNS 会被 udp/route 抢答；⑨ 迁移类时不能留 `instanceof DnsScatterDiscovery` 这类反向引用——模式标识改走 `discoveryMode()` 覆盖。
- 最近一次大任务结论：dnsjava 3.6.1（离线仓唯一版本）；scatter 的 DNS 发现已从 common 下沉为本模块 SPI 实现，**配置入口（`DnsScatterBuilder`）留在 common 的 `scatter.builder`**，common 中 `support/scatter` 对 `network.dns` 的 import 归零；门户测试起真实 UDP 服务端（127.0.0.1:0）验证记录回读与 NXDOMAIN，不依赖外网。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
