模块：utils-support-deeplearning-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter｜构建：pom.xml｜最后更新：2026-12-19

## 1. 模块说明

- 一句话定位：深度学习核心：模型管理引擎、AI能力接口、OpenCV实现、翻译器模式（utils-support-deeplearning-starter，utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter）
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
| 分类器门户的多标签分支（`ImageClassifier#classifyAttributes -> Map`，一次输出 8 头） | 支持 | `image/ImageClassifier.java` 的门户默认方法 + `DefaultImageClassifier` 实现；ONNX 侧由 `OnnxImageClassifier` 转发到同一实现；cface 属性模型按 `ImageClassifier` 注册（输出 `Map`）。产品路径探针 **18/18**，报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\` |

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
| ActionDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ActionDetector.java |
| AudioFingerprinter | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/audio/AudioFingerprinter.java |
| DepthEstimator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/DepthEstimator.java |
| EyeDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/EyeDetector.java |
| FaceClarityDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceClarityDetector.java |
| FaceDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceDetector.java、utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceDetector.java |
| FaceQualityAssessor | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceQualityAssessor.java |
| FaceRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/FaceRecognizer.java |
| FeatureExtractor | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/feature/FeatureExtractor.java |
| IdentificationEngine | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/engine/AbstractIdentificationEngine.java |
| ImageCaptioning | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageCaptioning.java |
| ImageClarityDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageClarityDetector.java |
| ImageClassifier | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageClassifier.java |
| ImageDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageDetector.java |
| ImageEnhancer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageEnhancer.java |
| ImageGenerator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageGenerator.java |
| ImageInpainter | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageInpainter.java |
| ImageQualityAssessor | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageQualityAssessor.java |
| ImageSegmenter | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/ImageSegmenter.java |
| LayoutDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/layout/LayoutDetector.java |
| LicensePlateRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/plate/LicensePlateRecognizer.java |
| LivenessDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/liveness/LivenessDetector.java |
| MattingService | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/MattingService.java |
| ModelProvider | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/engine/AbstractIdentificationEngine.java |
| OcrRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/ocr/OcrRecognizer.java |
| PedestrianDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/PedestrianDetector.java |
| PersonTrack | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/reid/PersonTrack.java |
| PoseEstimator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/pose/PoseEstimator.java |
| SmileDetector | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/face/SmileDetector.java |
| SpeakerDiarizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/audio/SpeakerDiarizer.java |
| SpeechEnhancer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/speech/SpeechEnhancer.java |
| SpeechRecognizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/speech/SpeechRecognizer.java |
| SpeechSynthesizer | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/speech/SpeechSynthesizer.java |
| TextTranslator | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/nlp/TextTranslator.java |
| VlmClient | - | -（消费） | utils-support-deeplearning-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/VlmClient.java |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：测试探针 `CliBudgetLogicProbe` 2 处、`AgentBackedChatClientProbe` 1 处（同时把 `getConstructor().newInstance()` 改为 `ReflectUtils.instantiate`）改用 `ReflectUtils.loadClass(...)`，保留 `Class.forName` 的受检异常语义；`mvn -o -q test-compile -Dmaven.test.skip=false` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 DefaultSpeakerDiarizer 常量命名~~（2026-12-14，证据：DEFAULT_energy_THRESHOLD→DEFAULT_ENERGY_THRESHOLD 本类唯一引用同步；全仓 rg 旧名残留 0；待模块编译输出回填）
- ~~新增多标签人脸属性契约 FaceAttributeAnalyzer + FaceAttributeInfo（cface 三件套之一）~~（2026-12-16 落码；**2026-12-17 按用户口径回退**：分类器门户本身已声明「单标签或多标签」，多标签是它的能力分支，不该另立门户——已删除该契约与实现，改为 `ImageClassifier#classifyAttributes` 门户默认方法 + `DefaultImageClassifier` 实现，cface 属性模型按 `ImageClassifier` 注册；探针 18/18，报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\`）
- ~~从 utils-support-core-parent 迁移到 utils-support-deeplearning-parent 分组~~（2026-12-19，证据：目录 + 叶子 POM `<parent>` + 两组 `<modules>`（core 删 module 与 DM 条目、deeplearning 加 module），GAV `com.chua:utils-support-deeplearning-starter:4.0.0.51` 与包名不变，外部消费方零改动；`mvn -o -q validate` EXIT=0，本模块与反向依赖 onnx-starter `clean compile -DskipTests` EXIT=0；两组 README、根 README 行数、本 MODULE.md 路径/§3 依据、架构设计.md、wevisone README 链接已同步；BOM=0/U+FFFD=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：AntigravityAgent、ClaudeCodeAgent、CliAsrAudioClient、CodexCliAgent、OpencodeServerAgent
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-19 完整从 `utils-support-core-parent` 迁移入 `utils-support-deeplearning-parent`（目录 + `<parent>` + 两组 `<modules>`，GAV/包名/宿主零改动），编译与文档同步见 §4；此前 2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
