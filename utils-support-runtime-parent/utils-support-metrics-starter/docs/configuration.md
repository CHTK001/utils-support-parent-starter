# utils-support-metrics-starter · 配置项

> 从 `@ConfigurationProperties` 自动抽取（2026-12-18）。无该注解时本模块没有可绑定配置，行为由代码常量或上游 starter 决定。

## `metrics`（MetricsProperties，utils-support-runtime-parent/utils-support-metrics-starter/src/main/java/com/chua/metrics/support/MetricsProperties.java）

| 字段 | 类型 | 默认值 |
| --- | --- | --- |
| `enabled` | `boolean` | `true` |
| `intervalMs` | `long` | `1000L` |
| `enableCpu` | `boolean` | `true` |
| `enableMemory` | `boolean` | `true` |
| `enableDisk` | `boolean` | `true` |
| `enableNetwork` | `boolean` | `true` |
| `enableProcess` | `boolean` | `false` |
| `enableGpu` | `boolean` | `true` |
| `enableBattery` | `boolean` | `true` |
| `enableLoad` | `boolean` | `true` |

```yaml
metrics:
  enabled: true
  intervalMs: 1000L
  enableCpu: true
  enableMemory: true
  enableDisk: true
  enableNetwork: true
  enableProcess: false
  enableGpu: true
  enableBattery: true
  enableLoad: true
```
