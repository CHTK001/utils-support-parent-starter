# utils-support-link-starter

链路层协议门户：基于 `utils-support-common-starter` 的 `LinkSocket` 门户，用纯 Java 实现 LLDP / CDP / LACP / IPv6 NDP / WoL 等 L2 协议编解码与轻量收发。

## 能力

| 协议 | 门户 | 形态 | 说明 |
| --- | --- | --- | --- |
| LLDP | `Lldp` / `LldpTlv` | 发 + 有界监听 | 802.1AB 邻居发现；标准 TLV（Chassis/Port/TTL/SystemName/…）编解码；`Lldp.discover` 真机可发现邻居 |
| CDP | `Cdp` | 被动解析 | Cisco SNAP 帧识别 + TLV 解析（Device ID / Platform / Port ID） |
| LACP | `Lacp` | 被动解析 | 802.3ad LACPDU 解析（actor/partner 系统 MAC 与端口） |
| IPv6 NDP | `Ndp` | 构造 + 解析 | ICMPv6 Neighbor Solicitation（校验和含伪首部）+ NA 解析 + 被请求节点多播地址 |
| WoL | `Wol` | 构造 | magic packet（6×FF + 16×MAC） |

统一入口是静态门面 `LinkProtocols`：

```java
import com.chua.link.support.LinkProtocols;
import com.chua.link.support.LldpTlv;
import com.chua.common.support.network.link.LinkAddress;

if (LinkProtocols.isAvailable()) {
    var src = LinkAddress.parse("02:11:22:33:44:55");
    var tlvs = Lldp.standardTlvs(src, "eth0", "my-host", 120);
    var neighbors = LinkProtocols.lldp().discover("eth0", tlvs, 3000);
}
```

## 平台与依赖

- 协议实现是纯 Java，编译/解析不依赖原生库，Windows/macOS 也可用。
- 真机收发需要 classpath 上有 `LinkSocketProvider` 的原生实现（当前 `utils-support-native-link` 仅 Linux `AF_PACKET` 可用，需 root/CAP_NET_RAW）；没有原生实现时 `LinkProtocols.isAvailable()=false`，调用方须 fail-open。
- 本模块只依赖 `utils-support-common-starter`，不依赖 `utils-support-native-link`。

## 构建

```bash
mvn -o clean test -Dmaven.test.skip=false -DskipTests=false
```

## 边界

- 只做 L2 协议编解码与轻量收发助手；不实现邻居表持久化、LACP 聚合控制等状态机。
- DHCP / EAPOL 尚未实现（见 docs/MODULE.md §6）。
