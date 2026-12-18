# utils-support-deeplearning-3d-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `chua.deeplearning.core`（Model3DConfig，utils-support-deeplearning-parent/utils-support-deeplearning-3d-starter/src/main/java/com/chua/deeplearning/support/core/api/Model3DConfig.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `enable` | `boolean` | `true` |
| `endpoint` | `String` | `"https://api.trellis.ai/v1"` |
| `apiKey` | `String` | `CommonConstant.EMPTY_STRING` |
| `connectTimeout` | `Duration` | `Duration.ofSeconds(30)` |
| `readTimeout` | `Duration` | `Duration.ofMinutes(5)` |
| `writeTimeout` | `Duration` | `Duration.ofSeconds(30)` |
| `defaultQuality` | `String` | `"standard"` |
| `defaultStyle` | `String` | `"original"` |
| `debugLog` | `boolean` | `false` |
| `maxConcurrent` | `int` | `5` |

```yaml
chua.deeplearning.core:
  enable: true
  endpoint: "https://api.trellis.ai/v1"
  apiKey: CommonConstant.EMPTY_STRING
  connectTimeout: Duration.ofSeconds(30)
  readTimeout: Duration.ofMinutes(5)
  writeTimeout: Duration.ofSeconds(30)
  defaultQuality: "standard"
  defaultStyle: "original"
  debugLog: false
  maxConcurrent: 5
```
