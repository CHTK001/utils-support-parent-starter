模块：utils-support-alibaba-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-cloud-parent/utils-support-alibaba-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：阿里云集成模块：OSS、语音、证书与通义千问大模型（utils-support-alibaba-starter，utils-support-parent-starter/utils-support-cloud-parent/utils-support-alibaba-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 6 个接口、6 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.chat.ChatClient、com.chua.common.support.ai.image.ImageClient、com.chua.common.support.network.ssl.AcmeProvider、com.chua.common.support.network.voice.VoiceCall、com.chua.common.support.storage.FileStorage、com.chua.payment.spi.PaymentChannel；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.chat.ChatClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.image.ImageClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.ssl.AcmeProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.ssl.AcmeProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.voice.VoiceCall（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.voice.VoiceCall 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.storage.FileStorage（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.storage.FileStorage 索引（实现明细见 §3） |
| SPI 实现组 com.chua.payment.spi.PaymentChannel（1 个实现） | 支持 | META-INF/extensions/com.chua.payment.spi.PaymentChannel 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.chat.ChatClient | alibaba | com.chua.alibaba.support.AlibabaChatClient | utils-support-alibaba-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | alibaba | com.chua.alibaba.support.image.AlibabaImageClient | utils-support-alibaba-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.ssl.AcmeProvider | cas | com.chua.alibaba.support.cas.AlibabaCasProvider | utils-support-alibaba-starter | 支持 | META-INF/extensions/com.chua.common.support.network.ssl.AcmeProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.voice.VoiceCall | alibaba-voice | com.chua.alibaba.support.voice.AlibabaVoiceCall | utils-support-alibaba-starter | 支持 | META-INF/extensions/com.chua.common.support.network.voice.VoiceCall 索引登记；本模块源码含实现类 |
| com.chua.common.support.storage.FileStorage | oss | com.chua.alibaba.support.storage.AliYunFileStorage | utils-support-alibaba-starter | 支持 | META-INF/extensions/com.chua.common.support.storage.FileStorage 索引登记；本模块源码含实现类 |
| com.chua.payment.spi.PaymentChannel | alipay | com.chua.alibaba.support.payment.AlipayProvider | utils-support-alibaba-starter | 支持 | META-INF/extensions/com.chua.payment.spi.PaymentChannel 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~删除本模块的短信 MessagePush 实现~~（2026-12-16，证据：`AlibabaSmsMessagePush` 与 `MessagePush` 索引行已删除，`dysmsapi20170525` 依赖与根 POM DM 条目已删除；短信统一由 `utils-support-sms-starter` 提供）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：AlibabaCasProvider、AlibabaChatClient、AlibabaImageClient、AlibabaVoiceCall、AliYunFileStorage
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
