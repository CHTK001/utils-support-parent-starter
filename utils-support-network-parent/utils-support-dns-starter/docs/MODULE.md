模块：utils-support-dns-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-dns-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：基于 dnsjava 的 DNS 权威服务端与解析客户端，补齐 common 内置 `simple`/`jndi` 之外的 UDP+TCP、EDNS(0) 能力。
- 依赖方向：上游 `utils-support-common-starter`（契约与 `ServerSetting`）+ `dnsjava:dnsjava`；下游 = 任何按 SPI 名取 DNS 实现的模块（scatter 只依赖门户，不依赖本模块）。
- 边界：归属本模块的业务 = DNS 报文编解码适配、内存 zone 应答、按类型查询与记录文本化；不归属 = 记录管理 API（`DnsProvider`，归云厂商 starter）、缓存/DNSSEC/AXFR（未实现，见 §6）、scatter 发现编排（归 `utils-support-common-starter` 的 `DnsScatterDiscovery`）。
- 装配入口：无 Spring 自动配置（纯 SPI 实现模块）；SPI 索引在 `src/main/resources/META-INF/extensions/`，三个文件分别登记 `Server`(`dns`)、`DnsServerProvider`(`dnsjava`)、`DnsResolverProvider`(`dnsjava`)。
- 协作契约（与相邻模块）：提供 `Server`（经 `AbstractServer`）、`DnsServerProvider`、`DnsResolverProvider` 实现；消费 common 的门户接口与 `DnsRecord`/`DnsConfig`/`ServerSetting`。scatter 侧新增 `dnsServerName`/`dnsPublisherName` 后按名从门户取用，方向固定 `dns-starter → common`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 权威应答 A/AAAA | 支持 | `DnsServer#toDnsRecord` 与 `DnsPortalTest#serverAndClientRoundTrip`（A 回读 127.0.0.1） |
| 权威应答 CNAME/NS/PTR | 支持 | `DnsServer#toDnsRecord` 构造 `CNAMERecord`/`NSRecord`/`PTRRecord`；门户测试未逐类型覆盖 |
| 权威应答 MX/TXT/SRV/SOA | 支持 | `DnsServer#buildMx`/`chunk`/`buildSrv`/`buildSoa`；SRV 与 TXT 由门户测试真实回读 |
| TXT 超 255 字节分块 | 支持 | `DnsServer#chunk`（按 UTF-8 边界切分）；`DnsPortalTest` 400 字符 TXT 回读一致 |
| UDP + TCP 双传输 | 支持 | `DnsServer#doStart` 同时 bind `DatagramSocket` 与 `ServerSocket`，TCP 按两字节长度前缀分帧 |
| EDNS(0) 与 TC 截断 | 支持 | `DnsServer#handle` 回显 `OPTRecord` 并按 payload 上限截断（512 / ≤1232） |
| zone 顶点 SOA 合成 | 支持 | `DnsServer#synthesizeSoa`（未登记 SOA 时应答 SOA 查询） |
| 客户端按类型查询 | 支持 | `DnsClient#resolve`（`Message.newQuery` + `Resolver.send`，非 NOERROR 返回空列表） |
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
| `com.chua.common.support.network.dns.DnsResolverProvider`（消费） | `jndi` | - | utils-support-common-starter | 支持 | `DnsScatterDiscovery#ensureResolver` 仅按门户名创建，缺 `dnsjava` 时回退 `jndi` |
| `com.chua.common.support.network.dns.DnsProvider`（消费） | 由宿主指定 | - | 云厂商 starter | 未实测 | scatter 按 `dnsPublisherName` 经门户创建；本仓库无真实云凭据，未跑通发布链路 |

## 4. 任务：已完成

- ~~新增 `utils-support-dns-starter`：dnsjava 实现 DNS 服务端（Server + DnsServerProvider 双门户，UDP/TCP/EDNS）与解析客户端（DnsResolverProvider），scatter 改为纯门户取用并支持按名创建三种提供商~~（2026-12-17，证据：模块 `mvn -o -q compile` EXIT=0；`DnsPortalTest` 2/2；编码 BOM=0 / U+FFFD=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- AXFR/IXFR、RFC 2136 动态更新、DNSSEC、DoT/DoH 未实现（原因：超出「权威应答 + 单次查询」定位；前置：明确上层真实需求后再按 dnsjava API 接入）
- 云 DNS 发布通道（`DnsProvider` 按名创建）未跑真实链路（原因：无云 DNS 凭据；前置：提供可用 zone 与 token）
- 客户端未做缓存与重试（原因：缓存属宿主策略，dnsjava `Cache` 由调用方装配）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`DnsServer`（`AbstractServer` + `DnsServerProvider`，SPI `dns`/`dnsjava`）、`DnsClient`（`DnsResolverProvider`，SPI `dnsjava`）；spi 索引三份在 `META-INF/extensions`。
- 当前有效口径：`ProtocolType.DNS` 已加；`DnsServerProvider.DNSJAVA` / `DnsResolverProvider.DNSJAVA|JNDI` 为门户常量；scatter 只 import `network.dns` 四件契约（`DnsConfig`/`DnsRecord`/`DnsProvider`/`DnsResolverProvider`/`DnsServerProvider`），新增 `dnsServerName`/`dnsPublisherName`/`dnsServerPort` 设置项。
- 易踩坑：① `DnsServer#doStart` 必须自己回收半绑定的 UDP/TCP 套接字——`AbstractServer.start()` 用 `PortBindRetry` 重试 `doStart`，残留 socket 会让第二次绑定直接失败；② `port=0` 必须原样传给 `DatagramSocket.bind`（先 UDP 取实际端口再绑 TCP 同一端口），并把实际端口回写 `setting.setPort`，否则 `getPort()` 与日志里的端口不对；③ TXT 单 character-string 上限 255 字节，超长按 UTF-8 字节切块（`DnsServer#chunk`），dnsjava 的 `TXTRecord(..., String)` 不自动分块；④ **`Resolver.setEDNS(int)` 的参数是 EDNS level 不是负载大小**，设负载要写 `setEDNS(0, 4096, 0, (List<EDNSOption>) null)`，传 4096 会导致查询超时（实测）；⑤ `Resolver.send()` 在 3.6.x 是接口 default 方法（`SimpleResolver` 只实现 `sendAsync`），别猜同步重载；⑥ 3.6.x 的 `Record` 取 TTL 是 **`getTTL()`**（大写），`Message.toWire()` 不抛受检 `IOException`（传 `toWire(int)` 才会在超限时抛 `WireParseException`）；⑦ 客户端空列表同时覆盖「查不到」与「上游故障」，不能据此判服务端异常。
- 最近一次大任务结论：dnsjava 3.6.1（离线仓唯一版本）；门户测试起真实 UDP 服务端（127.0.0.1:0）验证记录回读与 NXDOMAIN，不依赖外网。
