# utils-support-deeplearning-onnx-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 314 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Service["Service · 1"]
  L_Entity["Entity · 3"]
  L_Filter["Filter · 2"]
  L_Client["Client · 20"]
  L_Service -.-> L_Entity
  L_Entity -.-> L_Filter
  L_Filter -.-> L_Client
```

| 层 | 文件数 |
| --- | --- |
| Service | 1 |
| Entity | 3 |
| Filter | 2 |
| Client | 20 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_deeplearning_support_onnx["com.chua.deeplearning.support.onnx · 314"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.ai.audio.TextToAudioClient` | 6 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient |
| extensions | `com.chua.common.support.ai.audio.VirtualClient` | 18 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient |
| extensions | `com.chua.common.support.ai.chat.ChatClient` | 2 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.chat.ChatClient |
| extensions | `com.chua.common.support.ai.embedding.EmbeddingClient` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient |
| extensions | `com.chua.common.support.ai.feature.FeatureClient` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.feature.FeatureClient |
| extensions | `com.chua.common.support.ai.image.ImageClient` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.image.ImageClient |
| extensions | `com.chua.common.support.ai.moderation.ModerationClient` | 2 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.moderation.ModerationClient |
| extensions | `com.chua.common.support.ai.rerank.RerankClient` | 2 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.rerank.RerankClient |
| extensions | `com.chua.common.support.image.filter.ImageFilter` | 2 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.image.filter.ImageFilter |
| extensions | `com.chua.common.support.language.tokenizer.Tokenizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.common.support.language.tokenizer.Tokenizer |
| extensions | `com.chua.deeplearning.support.audio.AudioFingerprinter` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.audio.AudioFingerprinter |
| extensions | `com.chua.deeplearning.support.audio.SpeakerDiarizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.audio.SpeakerDiarizer |
| extensions | `com.chua.deeplearning.support.engine.ModelRegistrar` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar |
| extensions | `com.chua.deeplearning.support.face.EyeDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.face.EyeDetector |
| extensions | `com.chua.deeplearning.support.face.FaceClarityDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.face.FaceClarityDetector |
| extensions | `com.chua.deeplearning.support.face.FaceDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.face.FaceDetector |
| extensions | `com.chua.deeplearning.support.face.FaceQualityAssessor` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.face.FaceQualityAssessor |
| extensions | `com.chua.deeplearning.support.face.FaceRecognizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.face.FaceRecognizer |
| extensions | `com.chua.deeplearning.support.face.SmileDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.face.SmileDetector |
| extensions | `com.chua.deeplearning.support.feature.FeatureExtractor` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.feature.FeatureExtractor |
| extensions | `com.chua.deeplearning.support.image.ActionDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ActionDetector |
| extensions | `com.chua.deeplearning.support.image.DepthEstimator` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.DepthEstimator |
| extensions | `com.chua.deeplearning.support.image.ImageCaptioning` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageCaptioning |
| extensions | `com.chua.deeplearning.support.image.ImageClarityDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageClarityDetector |
| extensions | `com.chua.deeplearning.support.image.ImageClassifier` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageClassifier |
| extensions | `com.chua.deeplearning.support.image.ImageDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageDetector |
| extensions | `com.chua.deeplearning.support.image.ImageEnhancer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageEnhancer |
| extensions | `com.chua.deeplearning.support.image.ImageGenerator` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageGenerator |
| extensions | `com.chua.deeplearning.support.image.ImageQualityAssessor` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageQualityAssessor |
| extensions | `com.chua.deeplearning.support.image.ImageSegmenter` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.ImageSegmenter |
| extensions | `com.chua.deeplearning.support.image.MattingService` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.MattingService |
| extensions | `com.chua.deeplearning.support.image.PedestrianDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.PedestrianDetector |
| extensions | `com.chua.deeplearning.support.image.VlmClient` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.image.VlmClient |
| extensions | `com.chua.deeplearning.support.layout.LayoutDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.layout.LayoutDetector |
| extensions | `com.chua.deeplearning.support.liveness.LivenessDetector` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.liveness.LivenessDetector |
| extensions | `com.chua.deeplearning.support.nlp.TextTranslator` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.nlp.TextTranslator |
| extensions | `com.chua.deeplearning.support.ocr.OcrRecognizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.ocr.OcrRecognizer |
| extensions | `com.chua.deeplearning.support.plate.LicensePlateRecognizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.plate.LicensePlateRecognizer |
| extensions | `com.chua.deeplearning.support.pose.PoseEstimator` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.pose.PoseEstimator |
| extensions | `com.chua.deeplearning.support.reid.PersonTrack` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.reid.PersonTrack |
| extensions | `com.chua.deeplearning.support.speech.SpeechEnhancer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.speech.SpeechEnhancer |
| extensions | `com.chua.deeplearning.support.speech.SpeechRecognizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.speech.SpeechRecognizer |
| extensions | `com.chua.deeplearning.support.speech.SpeechSynthesizer` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.speech.SpeechSynthesizer |
| extensions | `com.chua.deeplearning.support.timeseries.TimeSeriesForecaster` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/extensions/com.chua.deeplearning.support.timeseries.TimeSeriesForecaster |
| services | `com.chua.deeplearning.support.engine.ModelRegistrar` | 1 | utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/resources/META-INF/services/com.chua.deeplearning.support.engine.ModelRegistrar |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
