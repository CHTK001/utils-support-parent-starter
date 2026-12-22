模块：utils-support-link-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-link-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：链路层协议门户（LLDP / CDP / LACP / IPv6 NDP / WoL），全部纯 Java，基于 common 的 `LinkSocket` 门户收发以太网帧。
- 依赖方向：上游 `utils-support-common-starter`（`LinkSocket` 门户 + `LinkAddress` / `LinkFrame` / `LinkEtherType` 等通用对象）；不依赖 `utils-support-native-link`（原生实现由 classpath 上的 `LinkSocketProvider` SPI 提供）。
- 边界：只做 L2 协议的编解码与轻量收发助手；不实现原生实现、不实现业务协议状态机（如 LLDP 邻居表持久化、LACP 聚合控制）；不依赖 Spring。链路层不可用时 `LinkProtocols.isAvailable()=false`，调用方 fail-open。
- 装配入口：静态门面 `LinkProtocols`（`lldp()` / `cdp()` / `lacp()` / `ndp()` / `wol()`）；各协议类为静态工具。
- 协作契约：经 common 的 `LinkSocket.isAvailable()` / `LinkSocket.open(...)` / `send` / `receive` 与底层交互；宿主需引入 `utils-support-native-link` 才能在 Linux 真机收发（Windows 原生仅 ARP 邻居表可用，其余协议降级）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| LLDP TLV 编解码 + 帧构造/解析 | 支持 | `LldpTlv` / `Lldp`；`LinkProtocolTest` 7/7；容器真机 `LLDP_LIVE_OK system=live-probe` |
| LLDP 邻居发现（发 + 有界监听） | 支持（需 Linux 原生） | `Lldp.discover`；真机 lo 回环验证 |
| CDP SNAP 帧识别 + TLV 被动解析 | 支持 | `Cdp`；真机 `CDP_LIVE_OK device=cisco-live` |
| LACP LACPDU 被动解析 | 支持 | `Lacp`；真机 `LACP_LIVE_OK actorPort=5 partnerPort=7` |
| IPv6 NDP NS 构造 + NA 解析（ICMPv6 校验和） | 支持 | `Ndp`；`LinkProtocolTest` 校验和/组播断言；真机 `NDP_SOLICITED_MC` |
| WoL magic packet 构造 | 支持 | `Wol`；真机 `WOL_LIVE_OK len=102` |
| Windows / macOS 真机收发 | 不支持 | 链路层原生实现目前只有 Linux AF_PACKET；协议编解码纯 Java 全平台可用，收发降级 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 本模块无 SPI 提供与消费 | — | — | — | — | `rg 'ServiceLoader\|@Spi\|META-INF/extensions' src/main` 命中 0；只经 common `LinkSocket` 门户消费底层 `LinkSocketProvider` SPI |

## 4. 任务：已完成

- ~~链路层协议模块（LLDP / CDP / LACP / NDP / WoL）~~（2026-12-21，证据：`mvn -o clean test -Dmaven.test.skip=false -DskipTests=false` Tests run 7 / Failures 0 / Errors 0 / Skipped 0；`mvn -o -q package -DskipTests` EXIT=0；容器真机 `192.168.200.200` 的 `mvn-build` 中 common jar + native-link jar + link-starter jar 同 classpath：`AVAILABLE=true` → `LLDP_LIVE_OK` → `WOL_LIVE_OK` → `CDP_LIVE_OK` → `LACP_LIVE_OK` → `NDP_SOLICITED_MC` → `LINK_PROTO_LIVE_OK`，`PROBE_EXIT=0`；编码 BOM=0 / NOT_UTF8=0 / U+FFFD=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- DHCP（UDP 67/68 封包 + option 解析）与 EAPOL（802.1X 状态机）尚未实现；当前五个协议是低复杂度的发现/构造类协议。

## 7. 上下文说明（大任务后必更新）

- 关键类：`LinkProtocols`（门面）、`LldpTlv` / `Lldp`、`Cdp`、`Lacp`、`Ndp`、`Wol`、`LinkProtocolBytes`（Internet Checksum / u16 / u32）。
- 设计约束：所有协议基于 common 的 `LinkSocket` 门户；协议编解码与原生实现解耦，Windows 原生不支持原始帧时全部协议降级（只有 ARP 预过滤在 native-link 走 `GetIpNetTable` 兜底）。
- 易踩坑：① `LinkFrame` 对载荷做防御性拷贝，构造后改原字节数组不影响帧内容（测试里要新建帧）；② LLDP TLV 头是 16 位（type 高 7 位 + length 低 9 位），CDP TLV 是 type(2)+length(2，含头)；③ NDP 校验和含 IPv6 伪首部且必须把 ICMPv6 校验和字段清零再算；④ 原始 VLAN 帧被内核剥离标签时由 native-link 的 `PACKET_AUXDATA` 还原，本模块只拿完整 `LinkFrame`。
- 最近一次大任务结论：2026-12-21 新建 `utils-support-link-starter`，在 network-parent 注册；实现 LLDP/CDP/LACP/NDP/WoL 五个纯 Java 协议，7/7 单测 + 容器真机全链路通过；命名统一为 `utils-support-link-starter`（用户定版，与 `utils-support-native-link` 区分：前者协议、后者原生实现）。
