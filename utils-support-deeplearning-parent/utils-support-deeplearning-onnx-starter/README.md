# utils-support-deeplearning-onnx-starter

ONNX Runtime 推理实现，通过 deeplearning 核心门面提供目标检测、分类、特征提取、OCR、版面分析、抠图、图像增强、文本嵌入和部分语音/文本模型。模型目录由 `OnnxModelRegistrar` 登记；目录存在不表示权重、词表、原生库已经就绪，也不表示所有模型都经过当前机器的推理验证。

## 安装与运行条件

JDK 25，版本与仓库一致：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-deeplearning-onnx-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

当前 POM 使用 DJL API / ONNX Runtime Engine / Hugging Face Tokenizers `0.36.0`，`cpu` profile 默认引入 `onnxruntime:1.30.0`，`gpu` profile 引入 `onnxruntime_gpu:1.30.0`。POM 中仍有提到旧 Runtime 版本的注释，依赖声明才是当前构建依据。

编译模块时可显式二选一：

```bash
mvn -o -pl utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter -am compile -DskipTests '-P!gpu,cpu'
mvn -o -pl utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter -am compile -DskipTests '-P!cpu,gpu'
```

这是本模块构建时的 profile；消费已发布依赖时，应核对实际依赖树，确保运行时只保留所选 Runtime。GPU 版还要求匹配的驱动、CUDA/cuDNN 原生运行库和具体翻译器的 GPU 配置，添加 jar 或设置 `Device.gpu()` 本身不能证明 CUDA 已启用。OpenCV 与 Tokenizers 也包含原生加载条件。

## 模型发现、路径与下载

```java
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.image.ImageDetector;

ModelRegistry.discoverAll();
var entry = ModelRegistry.get("paddleocrv6-medium-det");
if (entry == null) {
    throw new IllegalStateException("模型未注册");
}
System.out.println(entry.modelId());
System.out.println(entry.capabilityInterface());

// 按能力枚举，不要在调用方写死模型清单
var detectorModels = ModelRegistry.getModelIdsByCapability(ImageDetector.class);
System.out.println(detectorModels);
```

`discoverAll()` 通过 `META-INF/extensions` 扫描所有 `ModelRegistrar` 实现并触发类加载/注册；直接使用 `ModelRegistry.ensureDownloaded(modelId)` 前也要先发现模型。`getAll()` 返回全部条目，`getAllByCapability(Class)` / `getModelIdsByCapability(Class)` 按注册时声明的能力接口过滤，`hasCapability(Class)` 判断某能力是否有模型。下载只能使用该条目实际登记的地址，未登记 URL 的模型需要自行提供文件。不要把获取注册项当成模型可用性探测：注册成功只说明翻译器类与路径元数据存在。

`OnnxModelRegistrar` 中大量条目在注释里标记为「禁用」或整体注释掉（例如 `mobileclip-s0-vision` 的翻译器类当前不存在）。这些条目不会进入注册表，`listModels()` 也不会返回；不要从源码注释推断能力可用。

- `-Ddeeplearning.model.root-dir=...` 指定文件系统模型根目录，默认 `models/onnx`，相对于进程工作目录。
- `-Ddeeplearning.model.cache-dir=...` 指定 classpath 解压及下载缓存根目录，默认 `java.io.tmpdir/chua-dl-models`；目录必须可写且有足够空间。上述属性应在类初始化前配置。
- 支持文件系统模型和 classpath 资源；资源在 jar 内时会解压。模型所需的 tokenizer、字典、配置、ONNX external data 等伴随文件也必须齐全，不能只拷贝主 `.onnx`。
- 核心依赖不附带整套模型资源，本模块也不携带权重文件：内嵌模型资产放在 `utils-support-models-parent` 的资源 jar，外部模型按登记的 `downloadUrl` 获取。按登记路径手动布置文件，或另行安装所选模型的资源包；资源仓库独立维护。
- 主文件之外的附属文件（词表、配置、标签、外置权重）由注册条目的 `downloadFiles` 声明：相对路径按主文件远程目录拼接，绝对 URL 原样下载；单个附属文件失败只告警，不阻断主文件加载。ONNX 注册器已为 34 个模型登记这些文件（如 OCR 的 `dict.txt`/`inference.yml`、嵌入模型的 `tokenizer.json`、YOLO 的 `class.names.txt`、多文件模型的 `*.onnx_data`/`*.extra_file`）。
- Rerank / 内容审核两组翻译器额外支持**从 classpath 提取内嵌模型**：`BgeRerankerTranslator` 找 `nlp/rerank/<modelId>/`，`ToxicBertTranslator` 找 `nlp/moderation/<modelId>/`（来自 `utils-support-models-onnx-*` jar），解压到 `${java.io.tmpdir}/chua-embedded-models/{rerank|moderation}/<modelId>`；缓存命中直接复用，资源不存在才回落 `ModelRegistry` 外部目录或下载。内嵌模型不是必装项。
- 如原生库解压受限，可使用 Runtime 支持的 `-Donnxruntime.native.path=...` 指向匹配版本的原生库目录；目录中应直接存在平台所需库文件。

## 通用门面调用

检测、分类、版面、抠图和特征提取都先 `ModelRegistry.discoverAll()`，再用具体模型 ID 创建门面。模型 ID 来自注册表，不是供应商名。

```java
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.image.ImageDetector;
import com.chua.deeplearning.support.image.ImageClassifier;
import com.chua.deeplearning.support.image.MattingService;
import com.chua.deeplearning.support.layout.LayoutDetector;
import com.chua.deeplearning.support.feature.FeatureExtractor;
import com.chua.deeplearning.support.model.DetectionInfo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

ModelRegistry.discoverAll();
byte[] image = Files.readAllBytes(Path.of("input.jpg"));

// 目标检测：阈值与 NMS 不设置时用模型默认值
List<DetectionInfo> boxes = ImageDetector.create("yolov8s")
        .threshold(0.5f)
        .nms(0.4f)
        .device("cpu")
        .detect(image);
for (DetectionInfo box : boxes) {
    System.out.println(box.label() + " " + box.confidence()
            + " @ " + box.x() + "," + box.y() + " " + box.width() + "x" + box.height());
}

// 图像分类：classify 返回标签，classifyTopK 返回带置信度的前 k 项
String label = ImageClassifier.create("efficientnet-b1-classification").classify(image);
List<DetectionInfo> top3 = ImageClassifier.create("efficientnet-b1-classification")
        .topK(3)
        .classifyTopK(image, 3);

// 文档版面：detect 按类别返回矩形，parse 返回可直接展示的文本
var layout = LayoutDetector.create("pp-doc-layout").threshold(0.5f);
var regions = layout.detect(image);
String parsed = layout.parse(image);

// 抠图：输出透明背景 PNG 字节
byte[] png = MattingService.create("modnet").matte(image);

// 特征：图像与文本走同一模型族时才能比较
float[] imageVector = FeatureExtractor.create("clip-image-feature").extract(image);
float[] textVector = FeatureExtractor.create("clip-text-feature").extract("一只猫");
```

门面创建失败通常意味着模型未注册或翻译器类缺失；`ImageDetector.listModels()` 等方法返回的是「该能力接口下已注册的模型」，不会校验权重、字典或原生库是否就绪。注意 `modnet`、`matting-u2netp`、`matting-isnet` 等抠图模型注册时能力接口是 `Object.class`，所以 `MattingService.listModels()` 可能为空，但 `MattingService.create("modnet")` 仍可用模型 ID 直接创建；不要把能力清单为空当成模型不存在。

`OnnxImageDetector` / `OnnxImageClassifier` 等 ONNX 类本身是薄适配：`model("...")` 最终会转调对应门面。业务代码应优先使用 `ImageDetector.create(...)`、`ImageClassifier.create(...)` 等门面，让 SPI/注册表决定实现；直接 `new` 具体 ONNX 类只在需要 ONNX 专属扩展时使用。

`EmbeddingClient.create("onnx", "")` 走的是文本嵌入契约；`clip-image-feature` / `clip-text-feature` 走 `FeatureExtractor`，两者的向量空间和维度不要混用。设备参数只接受翻译器支持的标识；GPU 需要对应 Runtime、驱动和原生库同时就绪。

## OCR：检测、裁剪与行识别

`OcrPipeline` 位于 deeplearning 核心模块，本模块提供 ONNX 检测和识别适配。以下是放在方法体中的用法，`document.png` 是调用方提供的真实输入文件：

```java
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.ocr.OcrPipeline;
import java.nio.file.Files;
import java.nio.file.Path;

ModelRegistry.discoverAll();
var pipeline = OcrPipeline.builder()
        .detector("paddleocrv6-medium-det")
        .recognizer("paddleocrv6-medium-rec")
        .minConfidence(0.6f)
        .build();
byte[] image = Files.readAllBytes(Path.of("document.png"));
var results = pipeline.recognizeDetail(image);
System.out.println(results);
```

也可调用 `recognize(byte[])` 取得合并文本，或 `recognizeDetailWithImage(byte[])` 同时取得识别详情与结果图。tiny 对应 `paddleocrv6-det` / `paddleocrv6-rec`，medium 对应上述两个名称。识别模型还需要匹配的字典/配置文件。

可选构建项：

- `.direction("doc-orientation")`：四方向整图矫正，需要 `ocr/direction/doc_ori/model.onnx`；旧 `pp-word-rotate` 当前已停用，不能继续当作可用默认模型。
- `.enhancer("text-bsr")`：安装 `vision/text_restore/textbsr/textbsr.onnx` 后提供文字图像修复；是否并入识别流程由 `enhanceInPipeline` 或质量门控控制。单独 `enhance(byte[])` 返回增强图像。
- `qualityGate/blurThreshold` 控制模糊图处理，`cropPadding/cropMinHeight/cropRotateThreshold` 控制裁剪，`sortReadingOrder/minConfidence` 控制输出。不要用固定阈值保证所有文档的准确率。

`correct(byte[])` 是图像方向矫正入口。`OnnxOcrPipeline` 保留旧包兼容委托，实际编排仍由核心 `OcrPipeline` 执行。

## 文本嵌入

```java
import com.chua.common.support.ai.embedding.EmbeddingClient;

try (var embedding = EmbeddingClient.create("onnx", "")) {
    float[] vector = embedding.model("bge-small-zh-embedding")
            .embedding("需要检索的中文文本");
    System.out.println(vector.length);
}
```

`OnnxEmbeddingClient` 注册为 `onnx`，使用实际模型 ID。目录含 `minilm-embedding`、`bge-small-zh-embedding`、`bge-large-zh-embedding`、`embeddinggemma-2-embedding`、`wemm-embedding-2b/4b/9b`、`openembed-0.8b` 等；维度、分词、归一化和伴随资源由各模型翻译器决定，不要混用不同模型的向量。`openembed-0.8b` 为多模态嵌入（文本/图像/视觉文档统一 1024 维），权重与分词器内嵌于 `utils-support-models-onnx-openembed-0.8b` jar，目录缺少 `model.onnx` 时明确报未就绪，不下载、不伪造。

## 语音识别与合成

语音走 common 的 `VirtualClient`（ASR）与 `TextToAudioClient`（TTS），本模块注册的别名如下：

| 接口 | 注册名 | 说明 |
| --- | --- | --- |
| `VirtualClient` | `whisper` / `whisper-tiny` / `whisper-onnx` | Whisper 本地转写 |
| `VirtualClient` | `paraformer` / `paraformer-zh-small` / `paraformer-onnx` / `sherpa-onnx-paraformer` | Paraformer 中文 ASR |
| `VirtualClient` | `sensevoice` / `sensevoice-small` / `sense-voice` | SenseVoice ASR |
| `VirtualClient` | `zipformer` / `zipformer-zh-en` / `zipformer-streaming`、`zipformer-en` / `zipformer-en-offline`、`zipformer-zh` / `zipformer-zh-streaming` | Zipformer 流式/离线中英 ASR |
| `VirtualClient` | `onnx` | 通用 ONNX ASR 分派客户端 |
| `TextToAudioClient` | `onnx` | 通用 ONNX TTS 分派客户端 |
| `TextToAudioClient` | `moss-tts-nano` / `moss-tts` | 本地 MOSS-TTS-Nano（ONNX 权重，首次使用自动下载 TTS/Codec 模型） |
| `TextToAudioClient` | `vits` / `vits-icefall-zh`、`pocket-tts` | VITS / PocketTTS 本地合成 |

```java
import com.chua.common.support.ai.audio.VirtualClient;
import com.chua.common.support.ai.audio.TextToAudioClient;
import java.nio.file.Path;

String text = VirtualClient.create("whisper", "")
        .model("whisper-tiny")
        .language("zh")
        .transcribe(Path.of("speech.wav"));

byte[] wav = TextToAudioClient.create("moss-tts-nano", "")
        .voice("Junhao")
        .synthesize("你好，世界");
```

`moss-tts` 在本模块指**本地 ONNX MOSS-TTS-Nano**；云端 MOSS 模块刻意只注册 `moss` / `mosi`，不占用 `moss-tts`，避免 SPI 同名累加后取到错误实现。Whisper/Paraformer/SenseVoice/Zipformer 仍需要对应模型、词表与原生库；`moss-tts` 首次使用会按镜像下载模型，缓存目录与 `deeplearning.model.cache-dir` 一致。

## SPI 门面与注册名

除 `ModelRegistrar` 外，本模块还直接向 common / deeplearning 的能力门面注册实现。**门面名与模型 ID 是两回事**：门面名用于 `Xxx.create("onnx")`，模型 ID 用于 `model("...")` 或 `Xxx.create("<modelId>")`（门面按注册表解析）。

| 领域 | 接口 → 注册名 |
| --- | --- |
| 对话、生成与视觉语言 | `ChatClient` → `onnx`、`florence2`；`ImageClient` → `onnx`；`ImageGenerator` → `onnx`；`ImageCaptioning` → `onnx`；`VlmClient` → `OnnxVlmClient`（扩展文件按类名直接登记，没有短名） |
| 检索、审核与文本 | `EmbeddingClient` → `onnx`；`FeatureClient` → `onnx`；`FeatureExtractor` → `onnx`；`RerankClient` → `bge`、`onnx`；`ModerationClient` → `toxic-bert`、`onnx`；`Tokenizer` → `lac`；`TextTranslator` → `onnx` |
| 人脸与人体 | `FaceDetector`、`FaceRecognizer`、`FaceQualityAssessor`、`FaceClarityDetector`、`EyeDetector`、`SmileDetector`、`PersonTrack`、`PedestrianDetector`、`ActionDetector` → 均为 `onnx` |
| 图像处理 | `ImageDetector`、`ImageClassifier`、`ImageEnhancer`、`ImageSegmenter`、`MattingService`、`ImageQualityAssessor`、`ImageClarityDetector`、`DepthEstimator`、`LayoutDetector`、`LivenessDetector`、`OcrRecognizer`、`LicensePlateRecognizer`、`PoseEstimator` → 均为 `onnx`；`ImageFilter` → `depth-anything`、`anime-gan-v2-hayao` |
| 语音与时序 | `AudioFingerprinter`、`SpeakerDiarizer`、`SpeechEnhancer`、`SpeechRecognizer`、`SpeechSynthesizer`、`TimeSeriesForecaster` → 均为 `onnx`；`VirtualClient` / `TextToAudioClient` 的别名见上一节 |
| 模型目录 | `ModelRegistrar` → `OnnxModelRegistrar`（当前源码共 235 个模型 ID） |

> 注册名来自 `META-INF/extensions`；`getExtensions()` 返回大写名称，按名取实现不区分大小写。注册成功只代表翻译器类存在，不代表权重、词表与原生库就绪。

## 按任务选择模型

| 任务 | 门面/源码入口 | 登记示例 |
| --- | --- | --- |
| 检测与分类 | `ImageDetector` / `ImageClassifier` | YOLO 系列、`efficientnet-b1-classification` |
| 视觉特征、人脸与重识别 | `FeatureExtractor` 与对应翻译器 | `clip-image-feature`、`cn-clip-image`、`osnet-reid` |
| 文档版面 | `LayoutDetector` | `pp-doc-layout`、`doc-layout-yolo` |
| 抠图与分割 | 分割/抠图翻译器 | `modnet`、`matting-u2netp`、`matting-isnet` |
| 图像增强与人脸修复 | `ImageEnhancer` 与专用翻译器 | `real-esrgan`、`naf-net`、`onnx-gfpgan`、`anime-gan-v2-hayao` |
| 图像理解/描述 | `VlmClient` / 专用翻译器 | `florence2`、`vit-gpt2-captioning` |
| 文本审核 | 内容审核契约 / 专用翻译器 | `toxic-bert`（Toxic-BERT 多标签审核） |
| 分词/语言工具 | `Tokenizer` SPI | `lac`（LAC 分词） |
| 语音、文本任务 | 对应音频/文本翻译器 | `mms-tts-eng`、BERT/GPT 系列 |

门面名与模型 ID 分属不同命名空间，同一个字符串可能两边都存在：`florence2` 既是 `ChatClient` 的 SPI 名也是模型 ID，`toxic-bert` 既是 `ModerationClient` 的 SPI 名也是模型 ID，`anime-gan-v2-hayao` 既是 `ImageFilter` 名也是模型 ID；`lac` 只是 `Tokenizer` 的 SPI 名称。取用时按接口类型区分，不要把一个门面的名字直接当另一个门面的注册名。

完整名称及模型路径见 [OnnxModelRegistrar](src/main/java/com/chua/deeplearning/support/onnx/OnnxModelRegistrar.java)。部分条目因实现或资源缺失被注释停用，不能从注释推断为可调用能力。不同翻译器的输入输出类型也不完全相同，调用应经对应门面或确认注册项类型后进行。

本 README 的示例按源码签名核对；编译检查不下载模型、不启动推理，不代表上述模型的运行验收。

返回 [深度学习目录](../README.md) / [完整目录](../../README.md)。
