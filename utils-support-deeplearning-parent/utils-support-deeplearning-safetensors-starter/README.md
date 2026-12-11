# utils-support-deeplearning-safetensors-starter

通过 Python FastAPI 服务托管多种 AI 模型，Java 端通过 HTTP 调用进行推理。Java 模块只做协议与结果映射，不含模型权重，也不执行本地推理。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-deeplearning-safetensors-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 支持的模型类型

| 类型 | model_type | 说明 |
|------|-----------|------|
| LLM 文本生成 | `llm` | Qwen2.5/MiniMind2 等 |
| SVG 生成 | `qwen_svg` | Qwen-SVG（官方权重未发布，当前未就绪） |
| ASR 语音识别 | `asr` | Whisper/SenseVoice/Paraformer/MiniMind-3o |
| TTS 语音合成 | `tts` | Kokoro ONNX 本地模型 |
| 文生图 | `image_gen` | Stable Diffusion 系列 |
| 文本嵌入 | `text_embedding` | Sentence-Transformers |
| 换装 | `tryon` | Nano-Banana + Qwen-Image LoRA |
| 图像增强 | `image_enhance` | GPEN/人脸融合/卡通化 |
| 图像识别 | `image_recognition` | ResNeSt 分类 |
| 抠图分割 | `matting` | UNet 人像抠图 |
| 目标检测 | `detection` | 车牌/卡片检测 |
| 人脸检测 | `face_detection` | RetinaFace/MogFace |
| OCR | `ocr` | 文档文字识别 |
| 文档 OCR | `document_ocr` | OvisOCR2 / Unlimited-OCR 端到端文档转 Markdown |

### Qwen-SVG（`qwen_svg`）

- 文本 → SVG 代码（可含 `<path>` / `<text>` / `<animateTransform>` / `<cosine>` 等）。
- 生成上限默认 `max_new_tokens=8192`；只接受完整的 `<svg>…</svg>`，被截断会明确报错而不是返半张图。
- 输出经 `SvgSanitizer` 在服务端净化（去 `<script>`、事件属性、`javascript:`、外部链接、`<foreignObject>`）；
  **前端仍须用 iframe `sandbox` 渲染**，两层一起才安全。
- 官方权重尚未发布（HF / ModelScope 均未上线），当前调用会明确报「未就绪」。
- 单元测试（仓库默认 `maven.test.skip=true`，需显式打开）：
  `mvn -o test -Dmaven.test.skip=false -DskipTests=false -f utils-support-deeplearning-parent/utils-support-deeplearning-safetensors-starter/pom.xml`

## 已测试模型性能 (CPU)

### MiniMind-3o (Omni) — ASR + 文本生成

| 任务 | 输入 | 输出 | 耗时 | token/s |
|------|------|------|------|---------|
| ASR 中文 | zh.mp3 语音 | "早上8点5分。" | ~8s | — |
| 中文问答 | "1+1等于几？" | "1+1等于2。" + 解释 | 14.0s | 6.1 |
| 中文问答 | "写一个笑话" | 一句话笑话 | 0.8s | 25.4 |
| 英文问答 | "What is the capital of France?" | "The capital of France is Paris." | ~2s | ~15 |

> 模型路径: `D:/safetensor_models/_hf/models--jingyaogong--minimind-3o/`
> SenseVoice 编码器: `D:/safetensor_models/iic/SenseVoiceSmall/`

### Qwen2.5-0.5B-Instruct — LLM 文本生成

| 任务 | 输入 | 输出 | 耗时 | token/s |
|------|------|------|------|---------|
| 中文介绍 | "你好，请用中文介绍一下自己" | 自我介绍 | 19.2s | 12.0 |
| 英文问答 | "What is machine learning?" | 解释 | 11.6s | 11.1 |
| 英文创作 | "Write a haiku about spring" | 俳句 | 1.6s | 9.9 |
| 翻译 (中→英) | "今天天气真好，我们一起去公园散步吧。" | "Today the weather is really good..." | ~3s | ~15 |

> 模型路径: `D:/safetensor_models/Qwen/Qwen2.5-0.5B-Instruct/`

## Java 端调用

### 统一 SPI 门面（推荐）

业务代码只依赖公共 AI 门面，用 SPI 名 `safetensors` 选择本模块实现。模型 ID 来自 `SafeTensorModelRegistry`，不需要在代码里引用实现类。

```java
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.spi.ServiceProvider;

// 枚举当前 classpath 下的实现；包含本模块的 safetensors
System.out.println(ServiceProvider.of(ChatClient.class).getExtensions());

try (ChatClient chat = ChatClient.create("safetensors", "")) {
    String answer = chat.model("qwen2.5-0.5b").chatSync("你好");
    System.out.println(answer);
}

try (EmbeddingClient embedding = EmbeddingClient.create("safetensors", "")) {
    float[] vector = embedding.model("qwen3-embedding-8b").embedding("需要向量化的文本");
    System.out.println(vector.length);
}
```

模块注册的门面与模型类型：

| 门面 | SPI 名 | 模型类型过滤 | 可用模型示例 |
| --- | --- | --- | --- |
| `ChatClient` | `safetensors` | `llm`、`vlm` | `qwen2.5-0.5b`、`minimind-3v` |
| `EmbeddingClient` | `safetensors` | `text_embedding` | `qwen3-embedding-8b`、`gte-large` |
| `FeatureClient` | `safetensors` | `text_embedding`、`image_recognition` | 文本向量与图像识别特征 |
| `ImageClient` | `safetensors` | `image_gen` | `tiny-sd`、`sd1.5`、`flux1-schn` |
| `AudioClient` / `VirtualClient` | `safetensors` | `asr` | `whisper-large-v3`、`sensevoice` |
| `TextToAudioClient` | `safetensors` | `tts` | `kokoro`、`facade-tts` |
| `LayoutDetector` | 模型注册 | — | `indra-layout`、`oxr-layout`、`oxr-layout-detect` |
| `ModelRegistrar` | `SafeTensorModelRegistrar` | — | 把 `indra-layout` / `oxr-layout` / `oxr-layout-detect` 注册进 `ModelRegistry`（能力接口 `LayoutDetector`） |

`AudioClient` 与 `VirtualClient` 由同一个 `SafeTensorAudioClient` 实现，两个接口都注册为 `safetensors`；按能力接口取用即可，不要假设存在两个独立客户端。

`SafeTensorModelRegistry` 提供模型发现：`allModels()`、`byType("llm")`、`byId("qwen2.5-0.5b")`、`allTypes()`、`resolveType(modelId)`。注册表是 Python 服务 `MODEL_REGISTRY` 的 Java 镜像，**登记不等于权重已下载**；服务端实际能否加载由 `/models` 与本地模型目录决定。

**地址限制**：`SafeTensorBulkModelProvider` 把模型注册到 `ModelRegistry` 时使用硬编码的 `localhost:8765`，所以上述统一门面只适用于 Python 服务跑在本机 8765 的场景。服务在其它主机或端口时，应使用带 `host`/`port` 构造器的翻译器，或直接使用下面的 HTTP 客户端；修改 `ChatClientSetting.baseUrl` 不会改变这条 HTTP 地址。

### 直接使用 HTTP 客户端

`SafeTensorServiceClient` 不做模型名映射，`model_name` / `model_type` / `input` / `params` 原样发给 Python 服务；适合服务不在本机 8765、或需要直接访问 `train` / `download` 的场景。

```java
import com.chua.deeplearning.support.safetensors.SafeTensorServiceClient;
import java.util.Base64;
import java.util.Map;

var client = new SafeTensorServiceClient("127.0.0.1", 8765);
if (!client.health()) {
    throw new IllegalStateException("safetensor 服务未就绪");
}

// ASR 语音识别（MiniMind-3o）
var asr = client.infer("minimind-3o", "asr",
        Map.of("audio", Base64.getEncoder().encodeToString(audioBytes)),
        Map.of());

// LLM 文本生成（Qwen2.5）
var llm = client.infer("qwen2.5-0.5b", "llm",
        Map.of("text", "你的问题"),
        Map.of());

// 翻译（同 LLM，直接在 prompt 中指示翻译方向）
var translated = client.infer("qwen2.5-0.5b", "llm",
        Map.of("text", "Translate to English: 今天天气真好"),
        Map.of());
```

客户端方法：

| 方法 | 端点 | 超时 | 说明 |
| --- | --- | --- | --- |
| `health()` | `GET /health` | 5 秒 | 连接失败或非 200 返回 false，不抛异常。 |
| `infer(model, type, input, params)` | `POST /infer` | 30 分钟 | 非 200 抛 `RuntimeException`，消息含状态码与响应体。 |
| `train(model, type, input, params)` | `POST /train` | 30 分钟 | 训练/评估/保存/加载等操作，失败同样抛异常。 |
| `downloadModel(model, source, revision)` | `POST /download` | 1 小时 | `source` 为 `modelscope` / `huggingface`；`revision` 可为空。 |

构造器只接受 `host` 与 `port`，内部固定 `http://host:port` 和 HTTP/1.1，连接超时 30 秒。它没有关闭方法，JDK `HttpClient` 由 GC 回收。

`SafeTensorModelTranslator` 在推理异常时记录错误并返回 `null`，不会把异常抛给门面调用方；需要区分「服务失败」与「模型返回空」时应直接使用 `SafeTensorServiceClient`。

## Python 服务启动

```bash
# 便携环境
H:/environment/onnx/python/Scripts/python.exe python_service/safetensor_service.py

# 系统 Python
python python_service/safetensor_service.py --port 8765
```

### API 端点

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/health` | 健康检查 |
| GET | `/models` | 列出已下载模型 |
| POST | `/infer` | 模型推理 |
| POST | `/download` | 下载模型 |

## 前置依赖

```
pip install fastapi uvicorn transformers torch
pip install funasr librosa soundfile       # ASR (SenseVoice/Whisper)
pip install modelscope huggingface-hub    # 模型下载
pip install safetensors                   # SafeTensors 格式支持
```

## 模型注册表

所有可用模型定义在 `python_service/safetensor_models.py` 的 `MODEL_REGISTRY` 中。添加新模型只需在对应类型列表中追加条目：

```python
MODEL_REGISTRY = {
    "asr": [
        {"id": "whisper-large-v3", "ms": "iic/Whisper-large-v3"},
        {"id": "minimind-3o", "hf": "jingyaogong/minimind-3o", "source": "huggingface", "runner": "omni"},
        # 添加新模型...
    ],
}
```

### 模型下载源

- `source: "modelscope"` — 从 ModelScope 下载（默认，国内快速）
- `source: "huggingface"` — 从 HuggingFace 下载（自动使用 HF 镜像）

## 硬件要求

| 场景 | 最低要求 | 推荐配置 |
|------|---------|---------|
| LLM 0.5B (CPU) | 4GB RAM | 8GB RAM |
| ASR (SenseVoice) | 4GB RAM | 8GB RAM |
| 文生图 (SD) | 8GB RAM, 6GB VRAM | 16GB RAM, 8GB+ VRAM |
| GPU 推理 | CUDA 11.8+ | CUDA 12.x + 8GB+ VRAM |
