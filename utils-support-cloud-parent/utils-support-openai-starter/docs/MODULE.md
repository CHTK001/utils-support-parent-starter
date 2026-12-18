模块：utils-support-openai-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-cloud-parent/utils-support-openai-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：OpenAI 大模型集成模块（utils-support-openai-starter，utils-support-parent-starter/utils-support-cloud-parent/utils-support-openai-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 8 个接口、65 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.audio.TextToAudioClient、com.chua.common.support.ai.audio.VirtualClient、com.chua.common.support.ai.chat.ChatClient、com.chua.common.support.ai.chat.DecisionsClient、com.chua.common.support.ai.embedding.EmbeddingClient、com.chua.common.support.ai.image.ImageClient、com.chua.common.support.ai.translate.TranslateClient、com.chua.common.support.ai.video.VideoClient；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.audio.TextToAudioClient（6 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.audio.VirtualClient（6 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.chat.ChatClient（21 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.chat.DecisionsClient（13 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.embedding.EmbeddingClient（5 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.image.ImageClient（5 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.translate.TranslateClient（7 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.video.VideoClient（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.video.VideoClient 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.audio.TextToAudioClient | openai | com.chua.openai.support.audio.OpenAiTextToAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | openai-tts | com.chua.openai.support.audio.OpenAiTextToAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | siliconflow | com.chua.openai.support.audio.OpenAiTextToAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | sensetime | com.chua.openai.support.audio.OpenAiTextToAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | github | com.chua.openai.support.audio.OpenAiTextToAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | gitee | com.chua.openai.support.audio.OpenAiTextToAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | openai | com.chua.openai.support.audio.OpenAiAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | openai-asr | com.chua.openai.support.audio.OpenAiAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | siliconflow | com.chua.openai.support.audio.OpenAiAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sensetime | com.chua.openai.support.audio.OpenAiAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | github | com.chua.openai.support.audio.OpenAiAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | gitee | com.chua.openai.support.audio.OpenAiAudioClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | eac | com.chua.openai.support.EacChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | mercury | com.chua.openai.support.InceptionChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | inceptionlabs | com.chua.openai.support.InceptionChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | chatgpt | com.chua.openai.support.OpenAiAccessTokenChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | openai-access-token | com.chua.openai.support.OpenAiAccessTokenChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | pollinations | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | groq | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | qianfan | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | custom | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | opencode | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | kilo | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | openai | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | gitee | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | github | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | sensenova | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | sensetime | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | siliconflow | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | dots | com.chua.openai.support.OpenAiChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | openai-responses | com.chua.openai.support.OpenAiResponsesChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | openai-response | com.chua.openai.support.OpenAiResponsesChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | ptero | com.chua.openai.support.PteroChatClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | custom | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | jev | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | typesafe | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | systemone | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | system-one | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | decisions | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | dots | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | gitee | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | github | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | sensetime | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | siliconflow | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | openai | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.DecisionsClient | kilo | com.chua.openai.support.OpenAiDecisionsClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.DecisionsClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | openai | com.chua.openai.support.OpenAiEmbeddingClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | siliconflow | com.chua.openai.support.OpenAiEmbeddingClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | sensetime | com.chua.openai.support.OpenAiEmbeddingClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | github | com.chua.openai.support.OpenAiEmbeddingClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | gitee | com.chua.openai.support.OpenAiEmbeddingClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | gitee | com.chua.openai.support.image.OpenAiImageClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | github | com.chua.openai.support.image.OpenAiImageClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | siliconflow | com.chua.openai.support.image.OpenAiImageClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | openai | com.chua.openai.support.image.OpenAiImageClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | sensetime | com.chua.openai.support.image.OpenAiImageClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | openai | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | siliconflow | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | sensetime | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | github | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | gitee | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | dots | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.translate.TranslateClient | custom | com.chua.openai.support.OpenAiTranslateClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.translate.TranslateClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.video.VideoClient | agnes | com.chua.openai.support.video.AgnesVideoClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.video.VideoClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.video.VideoClient | openai | com.chua.openai.support.video.OpenAiVideoClient | utils-support-openai-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.video.VideoClient 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：OpenAiTextToAudioClient
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
