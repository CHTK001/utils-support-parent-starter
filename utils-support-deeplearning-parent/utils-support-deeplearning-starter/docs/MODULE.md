模块：utils-support-deeplearning-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-starter｜构建：pom.xml｜最后更新：2026-12-22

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

- ~~八文件限定效率与默认 Locale 语义复核：PipelineDebugUtil~~（2026-12-22，证据：全文 1–105 行五维审阅；保留 SNAPSHOT_TS 缓存，1 个使用点读取当前 FORMAT Locale；模块离线 `compile -DskipTests -Dmaven.test.skip=true` BUILD SUCCESS、真实 EXIT=0；核心 Java 双 Locale 对照 30 项通过、EXIT=0；源码及文档 BOM/NOT_UTF8/FFFD=0。未测图像落盘链路与性能 A/B。）

- ~~收敛核心依赖：移除 `onnxruntime-engine` 传递、`opencv` 改 `provided`、`KvCacheDecoder` 下沉 onnx-starter~~（2026-12-22，证据：`pom.xml` 仅保留 `utils-support-common-starter` + `ai.djl:api`（compile）、`org.openpnp:opencv`（provided）与 `junit-jupiter`（test）；`mvn -o -pl utils-support-deeplearning-starter dependency:tree` 输出 `ai.djl:api:jar:0.36.0:compile` 与 `org.openpnp:opencv:jar:4.9.0-0:provided`；`mvn -o -q -pl ...deeplearning-starter clean compile -DskipTests` 与 `install -DskipTests` EXIT=0；`install` 后 onnx/pytorch/safetensors 及 3d/agentscope/dl4j/jitllm/langchain4j/mxnet/opencv/paddle/sherpa/tensorflow `clean compile -DskipTests` EXIT=0；全仓复检 wevisone、ueba、spring-support-ai-starter、spring-support-ai-training-starter、spring-api-support-common-ai-starter `clean compile -DskipTests` EXIT=0（dl4j 的 `org.opencv.core.Mat` 由 `org.bytedeco:opencv` 传递提供，单源无冲突）；安装 jar 中 `com/chua/deeplearning/support/engine/KvCacheDecoder.class` 不存在，onnx-starter 产出 `com/chua/deeplearning/support/onnx/text/gemma3/KvCacheDecoder.class`；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：测试探针 `CliBudgetLogicProbe` 2 处、`AgentBackedChatClientProbe` 1 处（同时把 `getConstructor().newInstance()` 改为 `ReflectUtils.instantiate`）改用 `ReflectUtils.loadClass(...)`，保留 `Class.forName` 的受检异常语义；`mvn -o -q test-compile -Dmaven.test.skip=false` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 DefaultSpeakerDiarizer 常量命名~~（2026-12-14，证据：DEFAULT_energy_THRESHOLD→DEFAULT_ENERGY_THRESHOLD 本类唯一引用同步；全仓 rg 旧名残留 0；待模块编译输出回填）
- ~~新增多标签人脸属性契约 FaceAttributeAnalyzer + FaceAttributeInfo（cface 三件套之一）~~（2026-12-16 落码；**2026-12-17 按用户口径回退**：分类器门户本身已声明「单标签或多标签」，多标签是它的能力分支，不该另立门户——已删除该契约与实现，改为 `ImageClassifier#classifyAttributes` 门户默认方法 + `DefaultImageClassifier` 实现，cface 属性模型按 `ImageClassifier` 注册；探针 18/18，报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\`）
- ~~从 utils-support-core-parent 迁移到 utils-support-deeplearning-parent 分组~~（2026-12-19，证据：目录 + 叶子 POM `<parent>` + 两组 `<modules>`（core 删 module 与 DM 条目、deeplearning 加 module），GAV `com.chua:utils-support-deeplearning-starter:4.0.0.51` 与包名不变，外部消费方零改动；`mvn -o -q validate` EXIT=0，本模块与反向依赖 onnx-starter `clean compile -DskipTests` EXIT=0；两组 README、根 README 行数、本 MODULE.md 路径/§3 依据、架构设计.md、wevisone README 链接已同步；BOM=0/U+FFFD=0）
- ~~接入 open-anpr 车牌检测/识别模型（经现有 PlateDetector/ImageDetector/LicensePlateRecognizer 门户，不另立契约）~~（2026-12-21，证据：`OnnxModelRegistrar` 新增 `open-anpr-plate-detect`（640×640 YOLO+8 关键点）与 `open-anpr-plate-recognize`（168×48 CRNN+5 色）两条注册，均带 gitee 下载地址与镜像；`Yolo5PlateDetectTranslator` 后处理改为纯 Java 数组（原 `NDArray.booleanMask` 在 DJL Rust 引擎直接抛 `UnsupportedOperationException`）、修 `.div(55f)`→`div(255f)` 与 HWC→CHW 转置；`Yolo5PlateRecTranslator` 实现 `setModelPath(String)` 让外部权重生效（原只认 jar 内资源）、通道序改 BGR（原 RGB 把蓝牌判成黑牌）；`ModelRegistry.injectModelPath` 只在 relativePath 真能解析到存在的文件时才覆盖调用方路径；`DefaultImageDetector` 对车牌模型空结果做「四边各补半幅、114 灰底」重试并把框还原到原图（原版算法，检测命中 2/12→7/12）。探针 `temp/open-anpr-probe`：注册/能力清单 6/6 + 端到端检测→裁剪→识别 6/6，合计 **16/16 PASS**，真实出「藏A2222B(blue)」「鄂F8888警(white)」「绿牌(green)」等；两模块 `mvn -o -q compile` EXIT=0，BOM=0/U+FFFD=0；报告 `D:\ch\验收报告\07-平台能力\open-anpr车牌识别接入\`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：AntigravityAgent、ClaudeCodeAgent、CliAsrAudioClient、CodexCliAgent、OpencodeServerAgent
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；compile 依赖收敛为 `utils-support-common-starter` + `ai.djl:api`（`org.openpnp:opencv` 为 provided、不向下游传递；`onnxruntime-engine` 只在 onnx-starter 声明）
- 易踩坑：`opencv` 为 provided，调用 `ImageUtils` / `NDArrayUtils` / `LetterBoxUtils` / `OcrPipeline` / `FacePipeline` 的下游模块须自行声明 `org.openpnp:opencv`；`KvCacheDecoder` 已迁至 onnx-starter 的 `com.chua.deeplearning.support.onnx.text.gemma3` 包
- 最近一次大任务结论：2026-12-22 收敛核心依赖（移除 `onnxruntime-engine` 传递、`opencv` 改 provided、`KvCacheDecoder` 下沉 onnx-starter，编译证据见 §4）；此前 2026-12-19 完整从 `utils-support-core-parent` 迁移入 `utils-support-deeplearning-parent`（目录 + `<parent>` + 两组 `<modules>`，GAV/包名/宿主零改动），编译与文档同步见 §4；此前 2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
