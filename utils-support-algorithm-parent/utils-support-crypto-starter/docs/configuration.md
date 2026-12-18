# utils-support-crypto-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `chua.crypto`（CryptoProperties，utils-support-algorithm-parent/utils-support-crypto-starter/src/main/java/com/chua/crypto/support/spring/CryptoProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `enabled` | `boolean` | `true` |
| `keyPolicy` | `KeyPolicy` | `KeyPolicy.SERVER_BOUND` |
| `lifecycle` | `KeyLifecycle` | `KeyLifecycle.PERSISTENT` |
| `storeType` | `KeyStoreType` | `KeyStoreType.FILE` |
| `keyFile` | `String` | — |
| `secret` | `char[]` | — |
| `serverId` | `String` | — |
| `algorithm` | `String` | `"AES/GCM/NoPadding"` |
| `encryptConfigFiles` | `boolean` | `false` |
| `configFiles` | `List<String>` | `Wraps.list()` |
| `configBackup` | `boolean` | `false` |

```yaml
chua.crypto:
  enabled: true
  keyPolicy: KeyPolicy.SERVER_BOUND
  lifecycle: KeyLifecycle.PERSISTENT
  storeType: KeyStoreType.FILE
  keyFile: <<值>>
  secret: <<值>>
  serverId: <<值>>
  algorithm: "AES/GCM/NoPadding"
  encryptConfigFiles: false
  configFiles: Wraps.list()
  configBackup: false
```
