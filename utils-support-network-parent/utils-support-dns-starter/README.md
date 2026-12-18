# utils-support-dns-starter

DNS 服务端与解析客户端（基于 [dnsjava](https://github.com/dnsjava/dnsjava)），补齐 `utils-support-common-starter`
内置零依赖实现之外的能力：**UDP + TCP 双传输**、EDNS(0)、精确 RDATA 编解码。

## 坐标与依赖

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-dns-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

| 依赖 | 来源 | 用途 |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | 本模块 `pom.xml` 直接声明 | `Server` / `DnsServerProvider` / `DnsResolverProvider` 契约与 `ServerSetting` |
| `dnsjava:dnsjava` | 本模块 `pom.xml` 直接声明，版本由 `utils-support-network-parent` 的 `dependencyManagement` 单源管理 | DNS 报文编解码、记录 RDATA、EDNS(0) |
| `org.slf4j:slf4j-api` | 经 `utils-support-common-starter` 传递 | 日志 |

## 门户与 SPI 名

| 门户 | SPI 名 | 实现 |
| --- | --- | --- |
| `com.chua.common.support.network.server.Server` | `dns` | `DnsServer`（`ServerBuilder` / 服务端框架装配） |
| `com.chua.common.support.network.dns.DnsServerProvider` | `dnsjava` | `DnsServer` |
| `com.chua.common.support.network.dns.DnsResolverProvider` | `dnsjava` | `DnsClient` |

`utils-support-common-starter` 自带的 `simple`（UDP）与 `jndi`（JNDI 解析）保持不变，两者与本模块按 SPI 名选择。

## 用法

服务端：

```java
DnsServerProvider server = DnsServerProvider.create("dnsjava")
        .port(5353)
        .bindHost("127.0.0.1");
server.addRecord(DnsRecord.builder()
        .name("app.test.local").type("A").content("127.0.0.1").ttl(30).build());
server.start();
// ...
server.stop();
```

客户端：

```java
DnsResolverProvider client = DnsResolverProvider.create("dnsjava")
        .config(DnsConfig.builder().baseUrl("127.0.0.1:5353").build());
List<DnsRecord> records = client.resolve("app.test.local", "A");
```

进通用服务端框架（协议名 `dns`）：

```java
Server server = Server.builder()
        .setting(ServerSetting.builder().protocol("dns").host("0.0.0.0").port(53).build())
        .build();
```

作为 scatter 的 DNS 发现（类型化构建器，传输可选 tcp/udp）：

```java
Scatter scatter = DnsScatterBuilder.dnsTcp()     // 或 dnsUdp()
        .nodeId("node-dns@127.0.0.1:19951")
        .groupId("dns-group")
        .host("127.0.0.1")
        .port(19951)
        .zone("scatter.local")                    // 必填，缺失时 build() 直接失败
        .resolver("dnsjava")                      // 或 jndi
        .server("dnsjava")                        // 内嵌服务端；与 publisher() 二选一
        .serverPort(5353)                         // 0 = 系统分配
        .ttl(60)
        .build();
scatter.start();
```

`option()` 只接受 `dns.*` 前缀（传 `kcp.*` 会抛 `IllegalArgumentException`），端口/TTL 在 setter 内做范围校验。构建器位于 common 的 `com.chua.common.support.scatter.builder.DnsScatterBuilder`（配置入口统一在 common，本模块只提供 SPI 实现）。

## 能力与边界

- 支持：A / AAAA / CNAME / NS / PTR / MX / TXT / SRV / SOA 的记录登记与应答；ANY 查询；zone 顶点 SOA 合成
  （宿主未登记 SOA 时也能回答）；UDP（含 EDNS(0) 负载探测与 TC 截断）与 TCP（两字节长度前缀）；
  TXT 超 255 字节自动分块。
- 支持：客户端按类型查询，返回值统一为 `DnsRecord`（`content` 为文本形态，SRV 为
  `priority weight port target`、MX 为 `priority target`、SOA 为 7 段）。
- 不支持：递归解析与上游转发、AXFR/IXFR 区域传送、RFC 2136 动态更新、DNSSEC 签名与验证、DoT/DoH。
  需要这些能力时直接用 dnsjava 的 `ZoneTransferIn` / `Update` / `SimpleResolver`，或在外层网关实现——
  本模块刻意只做「权威应答 + 单次查询」。

## 测试

```bash
mvn -o test -f utils-support-network-parent/utils-support-dns-starter/pom.xml \
    -Dmaven.test.skip=false -DskipTests=false
```

`DnsPortalTest`（2 个用例）经门户入口起真实 UDP 服务端并查询：记录回读、SRV 三元组、TXT 超长分块、
NXDOMAIN 空结果、`Server` 门户按 `dns` 解析。
