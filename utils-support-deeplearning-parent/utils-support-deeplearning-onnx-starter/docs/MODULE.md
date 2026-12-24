模块：utils-support-deeplearning-onnx-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：ONNX 推理引擎模块：YOLO 检测、图像分类等模型推理（utils-support-deeplearning-onnx-starter，utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 44 个接口、70 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.audio.TextToAudioClient、com.chua.common.support.ai.audio.VirtualClient、com.chua.common.support.ai.chat.ChatClient、com.chua.common.support.ai.embedding.EmbeddingClient、com.chua.common.support.ai.feature.FeatureClient、com.chua.common.support.ai.image.ImageClient、com.chua.common.support.ai.moderation.ModerationClient、com.chua.common.support.ai.rerank.RerankClient 等 44 项；消费 SPI：com.chua.common.support.image.filter.ImageFilter
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.audio.TextToAudioClient（6 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.audio.VirtualClient（18 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.chat.ChatClient（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.embedding.EmbeddingClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.feature.FeatureClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.feature.FeatureClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.image.ImageClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.moderation.ModerationClient（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.moderation.ModerationClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.rerank.RerankClient（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.rerank.RerankClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.image.filter.ImageFilter（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.language.tokenizer.Tokenizer（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.language.tokenizer.Tokenizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.audio.AudioFingerprinter（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.audio.AudioFingerprinter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.audio.SpeakerDiarizer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.audio.SpeakerDiarizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.engine.ModelRegistrar（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.face.EyeDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.EyeDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.face.FaceClarityDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceClarityDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.face.FaceDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.face.FaceQualityAssessor（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceQualityAssessor 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.face.FaceRecognizer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceRecognizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.face.SmileDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.SmileDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.feature.FeatureExtractor（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.feature.FeatureExtractor 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ActionDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ActionDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.DepthEstimator（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.DepthEstimator 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageCaptioning（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageCaptioning 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageClarityDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageClarityDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageClassifier（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageClassifier 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageEnhancer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageEnhancer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageGenerator（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageGenerator 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageQualityAssessor（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageQualityAssessor 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.ImageSegmenter（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageSegmenter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.MattingService（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.MattingService 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.PedestrianDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.PedestrianDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.image.VlmClient（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.VlmClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.layout.LayoutDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.layout.LayoutDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.liveness.LivenessDetector（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.liveness.LivenessDetector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.nlp.TextTranslator（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.nlp.TextTranslator 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.ocr.OcrRecognizer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.ocr.OcrRecognizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.plate.LicensePlateRecognizer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.plate.LicensePlateRecognizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.pose.PoseEstimator（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.pose.PoseEstimator 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.reid.PersonTrack（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.reid.PersonTrack 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.speech.SpeechEnhancer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.speech.SpeechEnhancer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.speech.SpeechRecognizer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.speech.SpeechRecognizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.speech.SpeechSynthesizer（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.speech.SpeechSynthesizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.timeseries.TimeSeriesForecaster（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.timeseries.TimeSeriesForecaster 索引（实现明细见 §3） |
| cface 三件套（det 2.50M / rec 128 维 / attr 8 头） | 支持 | `face/CfaceFaceDetectorTranslator`、`face/CfaceFaceRecognizerTranslator`（`@OutputDimension(128)`）、`face/CfaceAttributeTranslator`；注册项 `cface-face-detector` / `cface-face-recognizer` / `cface-face-attribute`；真实 ONNX 推理 16/16，报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\` |
| 分类器门户多标签分支（`ImageClassifier#classifyAttributes`）的 ONNX 转发 | 支持 | `OnnxImageClassifier#classifyAttributes` → `ImageClassifier.create(model).classifyAttributes(...)`；cface 属性模型以 `ImageClassifier` 能力 + `Map` 输出注册（无独立 SPI 索引） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.audio.TextToAudioClient | moss-tts-nano | com.chua.deeplearning.support.onnx.audio.moss.MossTextToAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | moss-tts | com.chua.deeplearning.support.onnx.audio.moss.MossTextToAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | onnx | com.chua.deeplearning.support.onnx.OnnxTextToAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | vits-icefall-zh | com.chua.deeplearning.support.onnx.OnnxTextToAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | vits | com.chua.deeplearning.support.onnx.OnnxTextToAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.TextToAudioClient | pocket-tts | com.chua.deeplearning.support.onnx.OnnxTextToAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sherpa-onnx-paraformer | com.chua.deeplearning.support.onnx.audio.paraformer.ParaformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | paraformer | com.chua.deeplearning.support.onnx.audio.paraformer.ParaformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | paraformer-zh-small | com.chua.deeplearning.support.onnx.audio.paraformer.ParaformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | paraformer-onnx | com.chua.deeplearning.support.onnx.audio.paraformer.ParaformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sensevoice-small | com.chua.deeplearning.support.onnx.audio.sensevoice.SenseVoiceAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sensevoice | com.chua.deeplearning.support.onnx.audio.sensevoice.SenseVoiceAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | sense-voice | com.chua.deeplearning.support.onnx.audio.sensevoice.SenseVoiceAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | whisper-tiny | com.chua.deeplearning.support.onnx.audio.whisper.WhisperAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | whisper | com.chua.deeplearning.support.onnx.audio.whisper.WhisperAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | whisper-onnx | com.chua.deeplearning.support.onnx.audio.whisper.WhisperAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer-zh-en | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer-streaming | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer-en | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerEnAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer-en-offline | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerEnAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer-zh | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerZhAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | zipformer-zh-streaming | com.chua.deeplearning.support.onnx.audio.zipformer.ZipformerZhAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.audio.VirtualClient | onnx | com.chua.deeplearning.support.onnx.OnnxAudioClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.audio.VirtualClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | florence2 | com.chua.deeplearning.support.onnx.florence2.Florence2ChatClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.chat.ChatClient | onnx | com.chua.deeplearning.support.onnx.OnnxChatClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | onnx | com.chua.deeplearning.support.onnx.OnnxEmbeddingClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.feature.FeatureClient | onnx | com.chua.deeplearning.support.onnx.feature.OnnxFeatureClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.feature.FeatureClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | onnx | com.chua.deeplearning.support.onnx.OnnxImageClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.moderation.ModerationClient | toxic-bert | com.chua.deeplearning.support.onnx.moderation.OnnxModerationClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.moderation.ModerationClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.moderation.ModerationClient | onnx | com.chua.deeplearning.support.onnx.moderation.OnnxModerationClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.moderation.ModerationClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.rerank.RerankClient | bge | com.chua.deeplearning.support.onnx.rerank.OnnxRerankClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.rerank.RerankClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.rerank.RerankClient | onnx | com.chua.deeplearning.support.onnx.rerank.OnnxRerankClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.rerank.RerankClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | anime-gan-v2-hayao | com.chua.deeplearning.support.onnx.animegan.AnimeGanImageFilter | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | depth-anything | com.chua.deeplearning.support.onnx.depth.DepthAnythingImageFilter | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.language.tokenizer.Tokenizer | lac | com.chua.deeplearning.support.onnx.nlp.lac.LacTokenizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.common.support.language.tokenizer.Tokenizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.audio.AudioFingerprinter | onnx | com.chua.deeplearning.support.onnx.OnnxAudioFingerprinter | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.audio.AudioFingerprinter 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.audio.SpeakerDiarizer | onnx | com.chua.deeplearning.support.onnx.OnnxSpeakerDiarizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.audio.SpeakerDiarizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.engine.ModelRegistrar | - | com.chua.deeplearning.support.onnx.OnnxModelRegistrar | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.face.EyeDetector | onnx | com.chua.deeplearning.support.onnx.OnnxEyeDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.EyeDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.face.FaceClarityDetector | onnx | com.chua.deeplearning.support.onnx.OnnxFaceClarityDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceClarityDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.face.FaceDetector | onnx | com.chua.deeplearning.support.onnx.OnnxFaceDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.face.FaceQualityAssessor | onnx | com.chua.deeplearning.support.onnx.OnnxFaceQualityAssessor | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceQualityAssessor 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.face.FaceRecognizer | onnx | com.chua.deeplearning.support.onnx.OnnxFaceRecognizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.FaceRecognizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.face.SmileDetector | onnx | com.chua.deeplearning.support.onnx.OnnxSmileDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.face.SmileDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.feature.FeatureExtractor | onnx | com.chua.deeplearning.support.onnx.OnnxFeatureExtractor | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.feature.FeatureExtractor 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ActionDetector | onnx | com.chua.deeplearning.support.onnx.OnnxActionDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ActionDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.DepthEstimator | onnx | com.chua.deeplearning.support.onnx.OnnxDepthEstimator | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.DepthEstimator 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageCaptioning | onnx | com.chua.deeplearning.support.onnx.OnnxImageCaptioning | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageCaptioning 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageClarityDetector | onnx | com.chua.deeplearning.support.onnx.OnnxImageClarityDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageClarityDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageClassifier | onnx | com.chua.deeplearning.support.onnx.OnnxImageClassifier | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageClassifier 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageDetector | onnx | com.chua.deeplearning.support.onnx.OnnxImageDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageEnhancer | onnx | com.chua.deeplearning.support.onnx.OnnxImageEnhancer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageEnhancer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageGenerator | onnx | com.chua.deeplearning.support.onnx.OnnxImageGenerator | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageGenerator 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageQualityAssessor | onnx | com.chua.deeplearning.support.onnx.OnnxImageQualityAssessor | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageQualityAssessor 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.ImageSegmenter | onnx | com.chua.deeplearning.support.onnx.OnnxImageSegmenter | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.ImageSegmenter 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.MattingService | onnx | com.chua.deeplearning.support.onnx.OnnxMattingService | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.MattingService 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.PedestrianDetector | onnx | com.chua.deeplearning.support.onnx.OnnxPedestrianDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.PedestrianDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.image.VlmClient | - | com.chua.deeplearning.support.onnx.OnnxVlmClient | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.image.VlmClient 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.layout.LayoutDetector | onnx | com.chua.deeplearning.support.onnx.OnnxLayoutDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.layout.LayoutDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.liveness.LivenessDetector | onnx | com.chua.deeplearning.support.onnx.OnnxLivenessDetector | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.liveness.LivenessDetector 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.nlp.TextTranslator | onnx | com.chua.deeplearning.support.onnx.OnnxTextTranslator | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.nlp.TextTranslator 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.ocr.OcrRecognizer | onnx | com.chua.deeplearning.support.onnx.OnnxOcrRecognizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.ocr.OcrRecognizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.plate.LicensePlateRecognizer | onnx | com.chua.deeplearning.support.onnx.OnnxLicensePlateRecognizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.plate.LicensePlateRecognizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.pose.PoseEstimator | onnx | com.chua.deeplearning.support.onnx.OnnxPoseEstimator | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.pose.PoseEstimator 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.reid.PersonTrack | onnx | com.chua.deeplearning.support.onnx.OnnxPersonTrack | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.reid.PersonTrack 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.speech.SpeechEnhancer | onnx | com.chua.deeplearning.support.onnx.OnnxSpeechEnhancer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.speech.SpeechEnhancer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.speech.SpeechRecognizer | onnx | com.chua.deeplearning.support.onnx.OnnxSpeechRecognizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.speech.SpeechRecognizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.speech.SpeechSynthesizer | onnx | com.chua.deeplearning.support.onnx.OnnxSpeechSynthesizer | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.speech.SpeechSynthesizer 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.timeseries.TimeSeriesForecaster | onnx | com.chua.deeplearning.support.onnx.timeseries.TimestralTranslator | utils-support-deeplearning-onnx-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.timeseries.TimeSeriesForecaster 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | - | -（消费） | utils-support-deeplearning-onnx-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/java/com/chua/deeplearning/support/onnx/animegan/AnimeGanImageFilter.java、utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter/src/main/java/com/chua/deeplearning/support/onnx/depth/DepthAnythingImageFilter.java |

## 4. 任务：已完成

- ~~ONNX 审核/时序失败语义测试改回明确断言（移除 assumeTrue 弱化）~~（2026-12-24，证据：`OnnxModerationClientTest#unregisteredModelFailsExplicitlyOnText` 改用未注册模型 `no-such-moderation-model` 并 `assertThrows(IllegalStateException)` 断言消息点名模型；`TimeSeriesForecasterTest#forecastWithoutWeightsFailsExplicitly` / `#pointForecastWithoutWeightsFailsExplicitly` 在 `@TempDir` 空模型根目录/空下载缓存并临时通过 `ModelRegistry.setDownloader` 禁用远程下载（公开扩展点替身，只屏蔽外部网络，finally 还原）后，`assertThrows(IllegalStateException)` 断言消息含「Timestral-5M ONNX 权重文件未找到」；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter test -Dtest=OnnxModerationClientTest,TimeSeriesForecasterTest -Dmaven.test.skip=false -DskipTests=false` → OnnxModerationClientTest 4/4 + TimeSeriesForecasterTest 3/3，Failures: 0/Errors: 0/Skipped: 0；两文件 BOM=0/U+FFFD=0）

- ~~接收 `KvCacheDecoder`（ONNX Runtime KV cache 解码器，原 `utils-support-deeplearning-starter` 的 `engine` 包）~~（2026-12-22，证据：新增 `src/main/java/com/chua/deeplearning/support/onnx/text/gemma3/KvCacheDecoder.java`，`Gemma3Translator` 删除旧包 import；`mvn -o -q -pl ...onnx-starter clean compile -DskipTests` EXIT=0 且 `target/classes/com/chua/deeplearning/support/onnx/text/gemma3/KvCacheDecoder.class` 存在；`ai.onnxruntime` 依赖仅本模块使用，符合 R8 能力落点；BOM=0/严格 UTF-8/U+FFFD=0）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~接入 cface 三件套（人脸检测 / 128 维识别 / 8 头属性）~~（2026-12-16，证据：`mvn -o compile` EXIT=0；产品路径探针 16/16（det 3 脸、rec 同人 0.6925 异人 -0.0078、attr 8 头），报告 `D:\ch\验收报告\01-AI控制台\cface三件套接入\`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：MossTextToAudioClient、OnnxTextToAudioClient
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）；2026-12-22 接收 `KvCacheDecoder`（原 core starter `engine` 包）到 `com.chua.deeplearning.support.onnx.text.gemma3`，ONNX Runtime 相关类不再留在核心模块（证据见 §4）
- **本模块 `mvn test` 整包编译当前被既有问题挡住（2026-12-17 实测，与本轮改动无关）**：`src/test/.../VlmClientTest.java:37` 直接引用 `com.chua.deeplearning.support.wevisone.WevisoneVlClient`（该类属 `utils-support-deeplearning-wevisone-starter`，本模块 POM 没声明它的 test 依赖），testCompile 阶段报「找不到符号 com.chua.deeplearning.support.wevisone」。绕开办法：用 `mvn -o dependency:build-classpath -Dmdep.includeScope=test` 取测试类路径，`javac` 只编目标测试类，再用 `junit-platform-launcher`（`D:\maven-repo\org\junit\platform\junit-platform-launcher\6.1.3\...`）写个 `LauncherFactory` 小入口按类跑。2026-12-17 用此法跑 `FaceRecognizerTest/FaceDetectorTest/FaceQualityAssessorTest/FeatureExtractorTest/ImageDetectorTest/ImageClassifierTest` 共 **13/13 通过**。要根治需给本模块补 wevisone 的 test 依赖或把该断言改成按名取 SPI，不在本模块职责内。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
