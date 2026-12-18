# utils-support-skywalking-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `skywalking`（SkywalkingProperties，utils-support-middleware-parent/utils-support-skywalking-starter/src/main/java/com/chua/skywalking/support/config/SkywalkingProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `enabled` | `boolean` | `true` |
| `url` | `String` | `"http://127.0.0.1:12800"` |
| `username` | `String` | `""` |
| `password` | `String` | `""` |
| `timeout` | `long` | `5000L` |

```yaml
skywalking:
  enabled: true
  url: "http://127.0.0.1:12800"
  username: ""
  password: ""
  timeout: 5000L
```
