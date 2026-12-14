模块：utils-support-datasearch-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：数据搜索模块，提供视频、音乐资源搜索、WebDAV云存储、JDBC元数据、数据同步输入等能力（utils-support-datasearch-starter，utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、12 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.chat.pricing.ModelPricingProvider、com.chua.common.support.network.ip.pool.ProxyFetcher、com.chua.common.support.network.server.filter.ServerFilter；消费 SPI：com.chua.common.support.ai.chat.pricing.ModelPricingProvider、com.chua.common.support.datasearch.emoji.spi.EmojiProvider、com.chua.common.support.datasearch.music.spi.MusicSourceProvider、com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider、com.chua.common.support.datasearch.sms.spi.SmsCodeProvider、com.chua.common.support.datasearch.video.spi.ResourceProvider、EmojiProvider、ModelMetricsProvider 等 11 项
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.chat.pricing.ModelPricingProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.pricing.ModelPricingProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.ip.pool.ProxyFetcher（10 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.filter.ServerFilter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.chat.pricing.ModelPricingProvider | datasearch | com.chua.common.support.datasearch.pricing.spi.DataSearchModelPricingProvider | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.pricing.ModelPricingProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | databay | com.chua.common.support.datasearch.network.proxy.DatabayFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | free-proxy-list | com.chua.common.support.datasearch.network.proxy.FreeProxyListFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | getfreeproxy | com.chua.common.support.datasearch.network.proxy.GetFreeProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | monosans | com.chua.common.support.datasearch.network.proxy.MonosansProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | netvortex | com.chua.common.support.datasearch.network.proxy.NetVortexFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | openproxylist | com.chua.common.support.datasearch.network.proxy.OpenProxyListFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | proxifly | com.chua.common.support.datasearch.network.proxy.ProxiflyProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | proxy-scrape | com.chua.common.support.datasearch.network.proxy.ProxyScrapeFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | scdn | com.chua.common.support.datasearch.network.proxy.ScdnProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ip.pool.ProxyFetcher | thespeedx | com.chua.common.support.datasearch.network.proxy.TheSpeedXProxyFetcher | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | datasearch | com.chua.common.support.datasearch.server.filter.DataSearchServerFilter | utils-support-datasearch-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.pricing.ModelPricingProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/usage/spi/UsageFieldCompleter.java |
| com.chua.common.support.datasearch.emoji.spi.EmojiProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/server/filter/DataSearchServerFilter.java |
| com.chua.common.support.datasearch.music.spi.MusicSourceProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java、utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java |
| com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/pricing/PricingSyncer.java、utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/pricing/PricingSyncer.java |
| com.chua.common.support.datasearch.sms.spi.SmsCodeProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/sms/spi/impl/FreePhoneNumSmsCodeProvider.java |
| com.chua.common.support.datasearch.video.spi.ResourceProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java、utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/agent/AgentEditorProvider.java |
| EmojiProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/emoji/spi/EmojiProvider.java |
| ModelMetricsProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/pricing/spi/DataSearchModelPricingProvider.java |
| ProxyFetcher | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/network/proxy/ProxyFetcherFlow.java |
| ResourceProvider | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/video/spi/VideoSearchService.java |
| VipParser | - | -（消费） | utils-support-datasearch-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-starter/src/main/java/com/chua/common/support/datasearch/video/spi/VipParseService.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：spring-boot-autoconfigure optional→provided~~（2026-12-14，证据：DatabaseUsageParser 源码直接引用 @Component/@ConditionalOnProperty/ObjectProvider，转 provided 不传递；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DatabayFetcher、DataSearchModelPricingProvider、FreeProxyListFetcher、GetFreeProxyFetcher、MonosansProxyFetcher、NetVortexFetcher
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
