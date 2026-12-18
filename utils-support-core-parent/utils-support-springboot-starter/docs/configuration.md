# utils-support-springboot-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `chua.cluster`（ClusterProperties，utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/properties/ClusterProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `nodeId` | `String` | — |
| `host` | `String` | `"127.0.0.1"` |
| `scatterId` | `String` | `"default"` |
| `seeds` | `List<String>` | `Wraps.list()` |
| `servicePaths` | `List<String>` | `Wraps.list()` |
| `port` | `int` | `0` |
| `scatterPort` | `int` | `0` |
| `httpEnabled` | `boolean` | `true` |
| `tcpEnabled` | `boolean` | `false` |
| `balance` | `String` | `"weight"` |
| `timeoutMillis` | `long` | `3000` |
| `autoDiscoveryIntervalMillis` | `long` | `1000` |
| `serverEntries` | `List<ServerEntryProp>` | `Wraps.list()` |
| `servicePath` | `String` | — |
| `host` | `String` | — |
| `port` | `int` | — |
| `protocol` | `String` | `"http"` |
| `scatterId` | `String` | — |

```yaml
chua.cluster:
  nodeId: <<值>>
  host: "127.0.0.1"
  scatterId: "default"
  seeds: Wraps.list()
  servicePaths: Wraps.list()
  port: 0
  scatterPort: 0
  httpEnabled: true
  tcpEnabled: false
  balance: "weight"
  timeoutMillis: 3000
  autoDiscoveryIntervalMillis: 1000
```

## `collapse.executor`（CollapseProperties，utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/properties/CollapseProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `waitThreshold` | `int` | `10` |
| `collectingWaitTime` | `long` | `0` |

```yaml
collapse.executor:
  waitThreshold: 10
  collectingWaitTime: 0
```
