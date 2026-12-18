# utils-support-prometheus-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `prometheus`（PrometheusProperties，utils-support-middleware-parent/utils-support-prometheus-starter/src/main/java/com/chua/prometheus/support/config/PrometheusProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `enabled` | `boolean` | `true` |
| `url` | `String` | `"http://localhost:9090"` |
| `username` | `String` | — |
| `password` | `String` | — |
| `timeoutMs` | `int` | `5_000` |

```yaml
prometheus:
  enabled: true
  url: "http://localhost:9090"
  username: <<值>>
  password: <<值>>
  timeoutMs: 5_000
```
