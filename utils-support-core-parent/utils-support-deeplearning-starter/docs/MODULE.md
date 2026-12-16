模块：utils-support-deeplearning-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：深度学习核心：模型管理引擎、AI能力接口、OpenCV实现、翻译器模式（utils-support-deeplearning-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、9 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.agent.Agent、com.chua.common.support.ai.audio.VirtualClient、com.chua.deeplearning.support.engine.ModelRegistrar；消费 SPI：ActionDetector、AudioFingerprinter、DepthEstimator、EyeDetector、FaceClarityDetector、FaceDetector、FaceQualityAssessor、FaceRecognizer 等 35 项
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.agent.Agent（4 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.agent.Agent 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.audio.VirtualClient（4 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.engine.ModelRegistrar（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引（实现明细见 §3） |
| 多标签人脸属性能力 `FaceAttributeAnalyzer`（一次输出 8 头） | 支持 | `face/FaceAttributeAnalyzer.java` + `model/FaceAttributeInfo.java`；ONNX 实现在 onnx-starter（`OnnxFaceAttributeAnalyzer`）；产品路径探针 16/16，报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.agent.Agent | antigravity | com.chua.deeplearning.support.agent.cli.AntigravityAgent | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.agent.Agent 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.agent.Agent | claude-code | com.chua.deeplearning.support.agent.cli.ClaudeCodeAgent | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.agent.Agent 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.agent.Agent | codex-cli | com.chua.deeplearning.support.agent.cli.CodexCliAgent | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.agent.Agent 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.agent.Agent | opencode-server | com.chua.deeplearning.support.agent.opencode.OpencodeServerAgent | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.agent.Agent 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | parakeet | com.chua.deeplearning.support.audio.CliAsrAudioClient | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | parakeet-v3 | com.chua.deeplearning.support.audio.CliAsrAudioClient | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | nemo-speech | com.chua.deeplearning.support.audio.CliAsrAudioClient | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | nemo-speech-asr | com.chua.deeplearning.support.audio.CliAsrAudioClient | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.engine.ModelRegistrar | parakeet | com.chua.deeplearning.support.audio.CliAsrModelRegistrar | utils-support-deeplearning-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引登记；本模块源码含实现类 |
| ActionDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ActionDetector.java |
| AudioFingerprinter | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/audio/AudioFingerprinter.java |
| DepthEstimator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/DepthEstimator.java |
| EyeDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/EyeDetector.java |
| FaceClarityDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceClarityDetector.java |
| FaceDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceDetector.java、utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceDetector.java |
| FaceQualityAssessor | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceQualityAssessor.java |
| FaceRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceRecognizer.java |
| FeatureExtractor | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/feature/FeatureExtractor.java |
| IdentificationEngine | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/engine/AbstractIdentificationEngine.java |
| ImageCaptioning | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageCaptioning.java |
| ImageClarityDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageClarityDetector.java |
| ImageClassifier | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageClassifier.java |
| ImageDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageDetector.java |
| ImageEnhancer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageEnhancer.java |
| ImageGenerator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageGenerator.java |
| ImageInpainter | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageInpainter.java |
| ImageQualityAssessor | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageQualityAssessor.java |
| ImageSegmenter | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageSegmenter.java |
| LayoutDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/layout/LayoutDetector.java |
| LicensePlateRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/plate/LicensePlateRecognizer.java |
| LivenessDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/liveness/LivenessDetector.java |
| MattingService | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/MattingService.java |
| ModelProvider | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/engine/AbstractIdentificationEngine.java |
| OcrRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/ocr/OcrRecognizer.java |
| PedestrianDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/PedestrianDetector.java |
| PersonTrack | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/reid/PersonTrack.java |
| PoseEstimator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/pose/PoseEstimator.java |
| SmileDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/SmileDetector.java |
| SpeakerDiarizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/audio/SpeakerDiarizer.java |
| SpeechEnhancer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/speech/SpeechEnhancer.java |
| SpeechRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/speech/SpeechRecognizer.java |
| SpeechSynthesizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/speech/SpeechSynthesizer.java |
| TextTranslator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/nlp/TextTranslator.java |
| VlmClient | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/VlmClient.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 DefaultSpeakerDiarizer 常量命名~~（2026-12-14，证据：DEFAULT_energy_THRESHOLD→DEFAULT_ENERGY_THRESHOLD 本类唯一引用同步；全仓 rg 旧名残留 0；待模块编译输出回填）
- ~~新增多标签人脸属性契约 FaceAttributeAnalyzer + FaceAttributeInfo（cface 三件套之一）~~（2026-12-16，证据：`mvn -o install` EXIT=0；`FeatureModelMetadata.dimensionOf` 与 8 头结构化输出经产品路径探针验证，报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：AntigravityAgent、ClaudeCodeAgent、CliAsrAudioClient、CodexCliAgent、OpencodeServerAgent
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
