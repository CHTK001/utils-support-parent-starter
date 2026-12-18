模块：utils-support-deeplearning-sherpa-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-sherpa-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：sherpa-onnx 官方 JNI 集成：离线/流式语音识别（Paraformer / SenseVoice / Whisper /
        Zipformer-Transducer / Zipformer-CTC）、VITS/Matcha/Kokoro 语音合成与 Silero VAD 端点检测（utils-support-deeplearning-sherpa-starter，utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-sherpa-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、7 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.audio.TextToAudioClient、com.chua.common.support.ai.audio.VirtualClient、com.chua.deeplearning.support.engine.ModelRegistrar；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.audio.TextToAudioClient（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.audio.VirtualClient（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.engine.ModelRegistrar（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.audio.TextToAudioClient | sherpa | com.chua.deeplearning.support.sherpa.SherpaTextToAudioClient | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | sherpa-onnx | com.chua.deeplearning.support.sherpa.SherpaTextToAudioClient | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | sherpa-tts | com.chua.deeplearning.support.sherpa.SherpaTextToAudioClient | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sherpa | com.chua.deeplearning.support.sherpa.SherpaAudioClient | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sherpa-onnx | com.chua.deeplearning.support.sherpa.SherpaAudioClient | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sherpa-asr | com.chua.deeplearning.support.sherpa.SherpaAudioClient | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.engine.ModelRegistrar | - | com.chua.deeplearning.support.sherpa.SherpaModelRegistrar | utils-support-deeplearning-sherpa-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：删除零引用的 onnx-starter optional 依赖~~（2026-12-14，证据：主源码零 import、纠错经 ServiceProvider 按名取用，缺失走降级；删 optional 后 `mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：SherpaAudioClient、SherpaTextToAudioClient
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
