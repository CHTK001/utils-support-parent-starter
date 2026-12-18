# utils-support-webrtc-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `utils.webrtc`（WebRtcProperties，utils-support-network-parent/utils-support-webrtc-starter/src/main/java/com/chua/webrtc/config/WebRtcProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `server` | `Server` | `new Server()` |
| `protocol` | `String` | `ProtocolType.WS.name()` |
| `port` | `int` | `10000` |
| `autoStart` | `boolean` | `true` |
| `autoClose` | `boolean` | `true` |

```yaml
utils.webrtc:
  server: new Server()
  protocol: ProtocolType.WS.name()
  port: 10000
  autoStart: true
  autoClose: true
```
