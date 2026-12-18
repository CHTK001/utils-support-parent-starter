# utils-support-datasearch-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 356 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Service["Service · 2"]
  L_Filter["Filter · 1"]
  L_Provider["Provider · 194"]
  L_Client["Client · 1"]
  L_Service -.-> L_Filter
  L_Filter -.-> L_Provider
  L_Provider -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Service | 2 |
| Filter | 1 |
| Provider | 194 |
| Client | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_common_support_datasearch["com.chua.common.support.datasearch · 356"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.ai.chat.pricing.ModelPricingProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.chat.pricing.ModelPricingProvider |
| extensions | `com.chua.common.support.network.ip.pool.ProxyFetcher` | 10 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher |
| extensions | `com.chua.common.support.network.server.filter.ServerFilter` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter |
| services | `com.chua.common.support.ai.mcp.McpProvider` | 22 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.ai.mcp.McpProvider |
| services | `com.chua.common.support.datasearch.email.spi.EmailProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.email.spi.EmailProvider |
| services | `com.chua.common.support.datasearch.emoji.spi.EmojiProvider` | 3 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.emoji.spi.EmojiProvider |
| services | `com.chua.common.support.datasearch.exchange.spi.ExchangeRateProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.exchange.spi.ExchangeRateProvider |
| services | `com.chua.common.support.datasearch.express.spi.ExpressProvider` | 0 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.express.spi.ExpressProvider |
| services | `com.chua.common.support.datasearch.geocode.spi.GeocodeProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.geocode.spi.GeocodeProvider |
| services | `com.chua.common.support.datasearch.hanzi.spi.HanziProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.hanzi.spi.HanziProvider |
| services | `com.chua.common.support.datasearch.holiday.spi.HolidayProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.holiday.spi.HolidayProvider |
| services | `com.chua.common.support.datasearch.horoscope.spi.HoroscopeProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.horoscope.spi.HoroscopeProvider |
| services | `com.chua.common.support.datasearch.idiom.spi.IdiomProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.idiom.spi.IdiomProvider |
| services | `com.chua.common.support.datasearch.location.spi.LocationProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.location.spi.LocationProvider |
| services | `com.chua.common.support.datasearch.music.spi.MusicSourceProvider` | 2 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.music.spi.MusicSourceProvider |
| services | `com.chua.common.support.datasearch.phone.spi.PhoneLocationProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.phone.spi.PhoneLocationProvider |
| services | `com.chua.common.support.datasearch.plugin.spi.PluginOfflineProvider` | 12 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.plugin.spi.PluginOfflineProvider |
| services | `com.chua.common.support.datasearch.plugin.spi.PluginOnlineProvider` | 5 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.plugin.spi.PluginOnlineProvider |
| services | `com.chua.common.support.datasearch.poetry.spi.PoetryProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.poetry.spi.PoetryProvider |
| services | `com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider` | 4 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider |
| services | `com.chua.common.support.datasearch.region.spi.RegionProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.region.spi.RegionProvider |
| services | `com.chua.common.support.datasearch.skill.spi.SkillOfflineProvider` | 43 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.skill.spi.SkillOfflineProvider |
| services | `com.chua.common.support.datasearch.skill.spi.SkillOnlineProvider` | 7 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.skill.spi.SkillOnlineProvider |
| services | `com.chua.common.support.datasearch.sms.spi.SmsCodeProvider` | 2 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.sms.spi.SmsCodeProvider |
| services | `com.chua.common.support.datasearch.software.spi.SoftwareProvider` | 12 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.software.spi.SoftwareProvider |
| services | `com.chua.common.support.datasearch.typhoon.spi.TyphoonProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.typhoon.spi.TyphoonProvider |
| services | `com.chua.common.support.datasearch.usage.spi.UsageParser` | 49 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.usage.spi.UsageParser |
| services | `com.chua.common.support.datasearch.video.spi.ResourceProvider` | 21 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.video.spi.ResourceProvider |
| services | `com.chua.common.support.datasearch.video.spi.SubtitleSearchProvider` | 1 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.video.spi.SubtitleSearchProvider |
| services | `com.chua.common.support.datasearch.video.spi.VipParser` | 2 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.video.spi.VipParser |
| services | `com.chua.common.support.datasearch.weather.spi.WeatherProvider` | 4 | utils-support-datatask-parent/utils-support-datasearch-starter/src/main/resources/META-INF/services/com.chua.common.support.datasearch.weather.spi.WeatherProvider |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
